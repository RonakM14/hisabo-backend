package com.hisabo;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@EnabledIfEnvironmentVariable(named = "HISABO_TEST_URL", matches = ".+")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.login=local",
      "ledger.storage=postgres",
      "spring.profiles.active=local",
      "HISABO_JDBC_URL=${HISABO_TEST_URL}",
      "HISABO_DB_USER=${HISABO_TEST_USER}",
      "HISABO_DB_PASSWORD=${HISABO_TEST_PASSWORD:}"
    })
class PgHttpTest {
  @LocalServerPort int port;

  @Test
  void connect() throws Exception {
    var client = HttpClient.newHttpClient();
    String base = "http://127.0.0.1:" + port + "/api/";
    for (String path : new String[] {"profiles", "profiles/default/years/2026/xml", "years/2026"}) {
      var r =
          client.send(
              HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
              HttpResponse.BodyHandlers.ofString());
      assertEquals(200, r.statusCode(), r.body());
      if (path.endsWith("xml")) assertTrue(r.body().contains("<ledger"));
    }
  }
}
