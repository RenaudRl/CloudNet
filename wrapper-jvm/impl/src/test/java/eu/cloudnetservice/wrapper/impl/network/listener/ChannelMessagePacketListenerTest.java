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

package eu.cloudnetservice.wrapper.impl.network.listener;

import eu.cloudnetservice.driver.DriverEnvironment;
import eu.cloudnetservice.driver.channel.ChannelMessage;
import eu.cloudnetservice.driver.channel.ChannelMessageSender;
import eu.cloudnetservice.driver.event.EventListener;
import eu.cloudnetservice.driver.event.InvocationOrder;
import eu.cloudnetservice.driver.event.events.channel.ChannelMessageReceiveEvent;
import eu.cloudnetservice.driver.impl.event.DefaultEventManager;
import eu.cloudnetservice.driver.impl.network.standard.ChannelMessagePacket;
import eu.cloudnetservice.driver.impl.registry.DefaultServiceRegistry;
import eu.cloudnetservice.driver.inject.InjectionLayer;
import eu.cloudnetservice.driver.network.NetworkChannel;
import eu.cloudnetservice.driver.network.buffer.DataBuf;
import eu.cloudnetservice.driver.network.protocol.Packet;
import eu.cloudnetservice.driver.registry.ServiceRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

public class ChannelMessagePacketListenerTest {

  @BeforeAll
  static void setupServices() {
    // the object mapper used to (de)serialize the channel message is resolved through the service registry
    var bootLayer = InjectionLayer.boot();
    bootLayer.installAutoConfigureBindings(ChannelMessagePacketListenerTest.class.getClassLoader(), "driver");
    bootLayer.instance(ServiceRegistry.class).discoverServices(DefaultServiceRegistry.class);
  }

  @Test
  void testContentIsReleasedWhenAReceiveListenerThrows() {
    var capturedContents = new ArrayList<DataBuf>();
    var eventManager = new DefaultEventManager();
    eventManager.registerListener(new CapturingListener(capturedContents));
    eventManager.registerListener(new ThrowingListener());

    var listener = new ChannelMessagePacketListener(eventManager);
    var channel = Mockito.mock(NetworkChannel.class);

    // the thrown exception is irrelevant here, what matters is what remains allocated afterwards
    for (var i = 0; i < 20; i++) {
      try {
        listener.handle(channel, this.newMessagePacket(false));
      } catch (RuntimeException ignored) {
      }
    }

    Assertions.assertEquals(20, capturedContents.size());
    for (var content : capturedContents) {
      Assertions.assertFalse(content.accessible(), "channel message content was never released (leak)");
    }
  }

  @Test
  void testQueryIsAnsweredWhenAReceiveListenerThrows() {
    var eventManager = new DefaultEventManager();
    eventManager.registerListener(new ThrowingListener());

    var listener = new ChannelMessagePacketListener(eventManager);
    var channel = Mockito.mock(NetworkChannel.class);

    try {
      listener.handle(channel, this.newMessagePacket(true));
    } catch (RuntimeException ignored) {
    }

    // the wrapper always has to respond to a query, otherwise the sender waits until its query times out
    Mockito.verify(channel, Mockito.times(1)).sendPacket(Mockito.any(Packet.class));
  }

  @Test
  void testContentIsReleasedWhenNoReceiveListenerThrows() {
    var capturedContents = new ArrayList<DataBuf>();
    var eventManager = new DefaultEventManager();
    eventManager.registerListener(new CapturingListener(capturedContents));

    var listener = new ChannelMessagePacketListener(eventManager);
    var channel = Mockito.mock(NetworkChannel.class);
    for (var i = 0; i < 20; i++) {
      listener.handle(channel, this.newMessagePacket(false));
    }

    Assertions.assertEquals(20, capturedContents.size());
    for (var content : capturedContents) {
      Assertions.assertFalse(content.accessible(), "channel message content was never released (leak)");
    }
  }

  private ChannelMessagePacket newMessagePacket(boolean query) {
    var message = ChannelMessage.builder()
      .sender(ChannelMessageSender.of("Node-1", DriverEnvironment.NODE))
      .channel("test")
      .message("leak")
      .targetAll()
      .build(DataBuf.empty().writeString("payload"));
    var packet = new ChannelMessagePacket(message, false);
    if (query) {
      packet.uniqueId(UUID.randomUUID());
    }
    return packet;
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
