package com.hisabo;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.login=google", "ledger.storage=postgres", "spring.profiles.active=local",
      "GOOGLE_CLIENT_ID=fake-client", "GOOGLE_CLIENT_SECRET=fake-secret",
          "HISABO_ORIGIN=http://localhost:5173"
    })
class GoogleAccessTest {
  @LocalServerPort int port;

  @Test
  void loginBoundary() throws Exception {
    var client = HttpClient.newHttpClient();
    String base = "http://127.0.0.1:" + port + "/api/";
    for (String path : new String[] {"profiles", "profiles/default/years/2026/xml", "years/2026"}) {
      var r =
          client.send(
              HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
              HttpResponse.BodyHandlers.discarding());
      assertEquals(401, r.statusCode());
    }
    var rejected =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "profiles"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.discarding());
    assertEquals(403, rejected.statusCode());
    var login =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "oauth2/authorization/google")).GET().build(),
            HttpResponse.BodyHandlers.discarding());
    assertEquals(302, login.statusCode());
    String url = login.headers().firstValue("Location").orElseThrow();
    assertTrue(url.startsWith("https://accounts.google.com/"));
    assertTrue(url.contains("state=") && url.contains("nonce="));
  }
}
