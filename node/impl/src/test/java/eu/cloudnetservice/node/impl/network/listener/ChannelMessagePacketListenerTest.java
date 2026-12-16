/*
 * Copyright 2019-present CloudNetService team & contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package eu.cloudnetservice.node.impl.network.listener;

import eu.cloudnetservice.driver.ComponentInfo;
import eu.cloudnetservice.driver.DriverEnvironment;
import eu.cloudnetservice.driver.channel.ChannelMessage;
import eu.cloudnetservice.driver.channel.ChannelMessageSender;
import eu.cloudnetservice.driver.event.EventListener;
import eu.cloudnetservice.driver.event.InvocationOrder;
import eu.cloudnetservice.driver.event.events.channel.ChannelMessageReceiveEvent;
import eu.cloudnetservice.driver.impl.event.DefaultEventManager;
import eu.cloudnetservice.driver.impl.network.standard.ChannelMessagePacket;
import eu.cloudnetservice.driver.network.NetworkChannel;
import eu.cloudnetservice.driver.network.buffer.DataBuf;
import eu.cloudnetservice.node.cluster.NodeServerProvider;
import eu.cloudnetservice.node.impl.junit.EnableServicesInject;
import eu.cloudnetservice.node.impl.provider.NodeCloudMessenger;
import eu.cloudnetservice.node.service.CloudServiceManager;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

@EnableServicesInject
public class ChannelMessagePacketListenerTest {

  private static final String NODE_NAME = "Node-1";

  @Test
  void testContentIsReleasedWhenAReceiveListenerThrows() {
    var capturedContents = new ArrayList<DataBuf>();
    var eventManager = new DefaultEventManager();
    eventManager.registerListener(new CapturingListener(capturedContents));
    eventManager.registerListener(new ThrowingListener());

    var listener = this.newListener(eventManager);
    var channel = Mockito.mock(NetworkChannel.class);

    // the thrown exception is irrelevant here, what matters is what remains allocated afterwards
    for (var i = 0; i < 20; i++) {
      var packet = this.newMessagePacket();
      try {
        listener.handle(channel, packet);
      } catch (RuntimeException ignored) {
      }
    }

    Assertions.assertEquals(20, capturedContents.size());
    for (var content : capturedContents) {
      Assertions.assertFalse(content.accessible(), "channel message content was never released (leak)");
    }
  }

  @Test
  void testContentIsReleasedWhenNoReceiveListenerThrows() {
    var capturedContents = new ArrayList<DataBuf>();
    var eventManager = new DefaultEventManager();
    eventManager.registerListener(new CapturingListener(capturedContents));

    var listener = this.newListener(eventManager);
    var channel = Mockito.mock(NetworkChannel.class);
    for (var i = 0; i < 20; i++) {
      listener.handle(channel, this.newMessagePacket());
    }

    Assertions.assertEquals(20, capturedContents.size());
    for (var content : capturedContents) {
      Assertions.assertFalse(content.accessible(), "channel message content was never released (leak)");
    }
  }

  private ChannelMessagePacketListener newListener(DefaultEventManager eventManager) {
    // no node is known by the provider, so the message is never forwarded and the messenger releases the content
    var messenger = new NodeCloudMessenger(
      Mockito.mock(NodeServerProvider.class),
      Mockito.mock(CloudServiceManager.class));
    var componentInfo = new ComponentInfo(DriverEnvironment.NODE, NODE_NAME, NODE_NAME);
    return new ChannelMessagePacketListener(messenger, eventManager, componentInfo);
  }

  private ChannelMessagePacket newMessagePacket() {
    var message = ChannelMessage.builder()
      .sender(ChannelMessageSender.of("Lobby-1", DriverEnvironment.WRAPPER))
      .channel("test")
      .message("leak")
      .targetNode(NODE_NAME)
      .build(DataBuf.empty().writeString("payload"));
    return new ChannelMessagePacket(message, true);
  }

  public static final class CapturingListener {

    private final List<DataBuf> contents;

    private CapturingListener(List<DataBuf> contents) {
      this.contents = contents;
    }

    @EventListener(order = InvocationOrder.EARLY)
    public void handle(ChannelMessageReceiveEvent event) {
      this.contents.add(event.content());
    }
  }

  public static final class ThrowingListener {

    @EventListener(order = InvocationOrder.LATE)
    public void handle(ChannelMessageReceiveEvent event) {
      throw new IllegalStateException("listener failure");
    }
  }
}
