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

package eu.cloudnetservice.modules.s3;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import eu.cloudnetservice.driver.service.ServiceTemplate;
import eu.cloudnetservice.modules.s3.config.S3TemplateStorageConfig;
import eu.cloudnetservice.modules.s3.impl.S3TemplateStorage;
import eu.cloudnetservice.modules.s3.impl.S3TemplateStorageModule;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * Pagination of the object listing against a fake S3 endpoint (no docker needed). The fake follows the real S3
 * semantics: the second page is only served for the {@code NextContinuationToken} of the first page, and a response
 * only echoes {@code ContinuationToken} when the request carried one.
 */
class S3TemplateStorageListingTest {

  private static final String BUCKET = "cn-testing";
  private static final String SECOND_PAGE_TOKEN = "token-of-the-second-page";
  private static final int FIRST_PAGE_SIZE = 1000;
  private static final int SECOND_PAGE_SIZE = 500;
  private static final ServiceTemplate TEMPLATE = ServiceTemplate.builder()
    .prefix("global")
    .name("proxy")
    .storage("s3")
    .build();

  private static final int DELETE_BATCH_LIMIT = 1000;

  private static final AtomicInteger LIST_REQUESTS = new AtomicInteger();
  private static final AtomicInteger DELETED_KEYS = new AtomicInteger();

  private static HttpServer server;
  private static S3TemplateStorage storage;

  @BeforeAll
  @SuppressWarnings("HttpUrlsUsage")
  static void setupServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/" + BUCKET, S3TemplateStorageListingTest::handle);
    server.start();

    var module = Mockito.mock(S3TemplateStorageModule.class);
    Mockito.when(module.config()).thenReturn(new S3TemplateStorageConfig(
      "s3",
      BUCKET,
      "us-east-1",
      "accesskey",
      "secretkey",
      String.format("http://%s:%d", server.getAddress().getHostString(), server.getAddress().getPort()),
      false,
      true,
      true,
      false,
      false));
    storage = new S3TemplateStorage(module);
  }

  @AfterAll
  static void tearDown() {
    storage.close();
    server.stop(0);
  }

  @Test
  void testListingFollowsTheNextContinuationToken() {
    LIST_REQUESTS.set(0);

    var files = storage.listFiles(TEMPLATE, "", true);

    Assertions.assertEquals(FIRST_PAGE_SIZE + SECOND_PAGE_SIZE, files.size());
    Assertions.assertEquals(2, LIST_REQUESTS.get());
  }

  @Test
  void testDeleteSplitsRequestsAtTheS3KeyLimit() {
    DELETED_KEYS.set(0);

    Assertions.assertTrue(storage.delete(TEMPLATE));
    Assertions.assertEquals(FIRST_PAGE_SIZE + SECOND_PAGE_SIZE, DELETED_KEYS.get());
  }

  private static void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      if (exchange.getRequestMethod().equals("POST")) {
        // multi object delete: like the real s3, refuse more than 1000 keys per request
        var keys = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).split("<Key>").length - 1;
        DELETED_KEYS.addAndGet(keys);
        if (keys > DELETE_BATCH_LIMIT) {
          exchange.sendResponseHeaders(400, -1);
          return;
        }
        var empty = "<DeleteResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"/>".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, empty.length);
        exchange.getResponseBody().write(empty);
        return;
      }

      if (!exchange.getRequestMethod().equals("GET")) {
        // the bucket check on startup
        exchange.sendResponseHeaders(200, -1);
        return;
      }

      LIST_REQUESTS.incrementAndGet();
      var query = parseQuery(exchange.getRequestURI().getRawQuery());
      var requestToken = query.get("continuation-token");

      String body;
      if (requestToken == null) {
        body = page(0, FIRST_PAGE_SIZE, true, null, SECOND_PAGE_TOKEN);
      } else if (requestToken.equals(SECOND_PAGE_TOKEN)) {
        body = page(FIRST_PAGE_SIZE, SECOND_PAGE_SIZE, false, requestToken, null);
      } else {
        exchange.sendResponseHeaders(400, -1);
        return;
      }

      var bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/xml");
      exchange.sendResponseHeaders(200, bytes.length);
      exchange.getResponseBody().write(bytes);
    }
  }

  private static String page(int offset, int count, boolean truncated, String echoedToken, String nextToken) {
    var xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
      .append("<ListBucketResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">")
      .append("<Name>").append(BUCKET).append("</Name>")
      .append("<Prefix>global/proxy/</Prefix>")
      .append("<KeyCount>").append(count).append("</KeyCount>")
      .append("<MaxKeys>").append(FIRST_PAGE_SIZE).append("</MaxKeys>")
      .append("<IsTruncated>").append(truncated).append("</IsTruncated>");
    if (echoedToken != null) {
      xml.append("<ContinuationToken>").append(echoedToken).append("</ContinuationToken>");
    }
    if (nextToken != null) {
      xml.append("<NextContinuationToken>").append(nextToken).append("</NextContinuationToken>");
    }
    for (var index = offset; index < offset + count; index++) {
      xml.append("<Contents><Key>global/proxy/file").append(index).append(".txt</Key>")
        .append("<LastModified>2026-11-24T10:00:00.000Z</LastModified>")
        .append("<Size>1</Size><StorageClass>STANDARD</StorageClass></Contents>");
    }
    return xml.append("</ListBucketResult>").toString();
  }

  private static Map<String, String> parseQuery(String rawQuery) {
    Map<String, String> result = new HashMap<>();
    if (rawQuery != null) {
      for (var pair : rawQuery.split("&")) {
        var split = pair.split("=", 2);
        result.put(
          URLDecoder.decode(split[0], StandardCharsets.UTF_8),
          split.length > 1 ? URLDecoder.decode(split[1], StandardCharsets.UTF_8) : "");
      }
    }
    return result;
  }
}
