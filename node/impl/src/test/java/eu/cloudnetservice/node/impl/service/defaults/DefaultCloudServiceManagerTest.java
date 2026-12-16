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

package eu.cloudnetservice.node.impl.service.defaults;

import eu.cloudnetservice.driver.provider.SpecificCloudServiceProvider;
import eu.cloudnetservice.driver.service.ServiceId;
import eu.cloudnetservice.node.service.CloudService;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

public class DefaultCloudServiceManagerTest {

  @Test
  void testDeleteAllCloudServicesContinuesAfterAServiceFailed() throws ReflectiveOperationException {
    this.assertEveryServiceIsHandled(CloudService::delete, DefaultCloudServiceManager::deleteAllCloudServices);
  }

  @Test
  void testStopAllCloudServicesContinuesAfterAServiceFailed() throws ReflectiveOperationException {
    this.assertEveryServiceIsHandled(CloudService::stop, DefaultCloudServiceManager::stopAllCloudServices);
  }

  @Test
  void testStartAllCloudServicesContinuesAfterAServiceFailed() throws ReflectiveOperationException {
    this.assertEveryServiceIsHandled(CloudService::start, DefaultCloudServiceManager::startAllCloudServices);
  }

  // The service that is handled first throws a NullPointerException (the iteration order of the manager is not
  // defined, so the failing service cannot be picked up front). All other services have to be handled regardless.
  private void assertEveryServiceIsHandled(
    Consumer<CloudService> serviceAction,
    Consumer<DefaultCloudServiceManager> managerAction
  ) throws ReflectiveOperationException {
    var manager = this.newManager();
    var handled = new ArrayList<String>();
    var failedOnce = new AtomicBoolean();

    for (var index = 0; index < 4; index++) {
      var name = "service-" + index;
      var service = Mockito.mock(CloudService.class);
      var serviceId = Mockito.mock(ServiceId.class);
      Mockito.when(serviceId.name()).thenReturn(name);
      Mockito.when(service.serviceId()).thenReturn(serviceId);
      Mockito.doAnswer(_ -> {
        handled.add(name);
        if (failedOnce.compareAndSet(false, true)) {
          throw new NullPointerException("simulated failure of " + name);
        }
        return null;
      }).when(service).delete();
      Mockito.doAnswer(_ -> {
        handled.add(name);
        if (failedOnce.compareAndSet(false, true)) {
          throw new NullPointerException("simulated failure of " + name);
        }
        return null;
      }).when(service).stop();
      Mockito.doAnswer(_ -> {
        handled.add(name);
        if (failedOnce.compareAndSet(false, true)) {
          throw new NullPointerException("simulated failure of " + name);
        }
        return null;
      }).when(service).start();
      manager.knownServices.put(UUID.randomUUID(), service);
    }

    try {
      managerAction.accept(manager);
    } catch (RuntimeException ignored) {
      // the failure itself is irrelevant here, what matters is which services were still handled
    }

    Assertions.assertTrue(failedOnce.get(), "no service was handled at all");
    Assertions.assertEquals(4, handled.size(), "services after the failing one were skipped: " + handled);
  }

  // The real constructor wires RPC handlers, data sync and the configuration preparers, none of which matters for the
  // start/stop/delete loops. The manager is therefore created without running it, only the service map is installed.
  private DefaultCloudServiceManager newManager() throws ReflectiveOperationException {
    var manager = Mockito.mock(DefaultCloudServiceManager.class, Mockito.CALLS_REAL_METHODS);
    var knownServices = DefaultCloudServiceManager.class.getDeclaredField("knownServices");
    knownServices.setAccessible(true);
    knownServices.set(manager, new ConcurrentHashMap<UUID, SpecificCloudServiceProvider>());
    return manager;
  }
}
