package com.hisabo;

import static org.junit.jupiter.api.Assertions.*;

import com.hisabo.domain.Ledger.*;
import com.hisabo.profile.*;
import com.hisabo.storage.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

@EnabledIfEnvironmentVariable(named = "HISABO_TEST_URL", matches = ".+")
class PgLedgerTest {
  ProfileService open(String subject) throws Exception {
    var ds = new PGSimpleDataSource();
    ds.setURL(System.getenv("HISABO_TEST_URL"));
    ds.setUser(System.getenv("HISABO_TEST_USER"));
    ds.setPassword(System.getenv("HISABO_TEST_PASSWORD"));
    return ProfileService.postgres(
        new PgWorkspace(ds, "integration-test", subject), new ExcelLedgerWriter());
  }

  @Test
  void isolation() throws Exception {
    String subject = UUID.randomUUID().toString();
    var a = open(subject);
    var again = open(subject);
    var b = open(UUID.randomUUID().toString());
    try {
      var tx =
          new TransactionInput(
              0L,
              Type.EXPENSE,
              "Refund",
              new BigDecimal("-6.00"),
              "FOOD",
              Account.CHECKING,
              LocalDate.of(2026, 1, 1),
              "note",
              "tag",
              true);
      var saved = a.add("default", 2026, tx);
      assertEquals(saved.months(), again.year("default", 2026).months());
      assertThrows(XmlLedgerStore.ConflictException.class, () -> again.add("default", 2026, tx));
      assertTrue(b.year("default", 2026).months().getFirst().transactions().isEmpty());
      byte[] xml = again.xml("default", 2026);
      b.importXml("default", 2026, xml);
      assertEquals(saved.months(), b.year("default", 2026).months());
      assertThrows(XmlLedgerStore.ConflictException.class, () -> b.importXml("default", 2026, xml));
      assertThrows(IllegalArgumentException.class, () -> b.importXml("default", 2025, xml));
      assertThrows(
          IllegalArgumentException.class,
          () -> b.importXml("default", 2026, "<!DOCTYPE ledger><ledger/>".getBytes()));
    } finally {
      a.cleanup();
      again.cleanup();
      b.cleanup();
    }
  }
}
