package com.hisabo;

import static org.junit.jupiter.api.Assertions.*;

import com.hisabo.api.PlanningController;
import com.hisabo.mortgage.MortgageService;
import com.hisabo.profile.*;
import com.hisabo.storage.XmlLedgerStore;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SampleProfileTest {
  @TempDir Path root;

  @Test
  void sampleProfilePersistsEveryWorkspaceAndKeepsExistingDataIntact() throws Exception {
    var profiles =
        new ProfileService(
            root.toString(), new XmlLedgerStore(root.toString()), new ExcelLedgerWriter());
    var existing = profiles.create("Existing household");
    var existingLedger = profiles.year(existing.id(), LocalDate.now().getYear());
    var before = new HashMap<Path, byte[]>();
    try (var paths = Files.walk(root.resolve("profiles").resolve(existing.id()))) {
      for (var path : paths.filter(Files::isRegularFile).toList())
        before.put(path, Files.readAllBytes(path));
    }
    var sample = profiles.createDemo();
    assertEquals(ProfileService.Template.MORTGAGE, sample.template());
    assertEquals("Test / Demo", sample.name());
    var ledger = profiles.year(sample.id(), LocalDate.now().getYear());
    assertTrue(ledger.demo());
    assertFalse(ledger.months().get(LocalDate.now().getMonthValue() - 1).transactions().isEmpty());
    assertFalse(ledger.deletedTransactions().isEmpty());
    assertEquals(existingLedger.months(), profiles.year(existing.id(), ledger.year()).months());
    for (var file : before.entrySet())
      assertArrayEquals(file.getValue(), Files.readAllBytes(file.getKey()));
    var planning = new PlanningController(profiles);
    var plan = planning.read(sample.id());
    assertFalse(plan.debts().isEmpty());
    assertFalse(plan.goals().isEmpty());
    assertFalse(plan.finance().entries().isEmpty());
    assertFalse(plan.workspace().accounts().isEmpty());
    assertEquals(12, plan.workspace().income().size());
    assertDoesNotThrow(() -> planning.save(sample.id(), plan));
    var mortgage = new MortgageService(profiles).read(sample.id());
    assertNotNull(mortgage.analysis());
    assertFalse(mortgage.scenario().oneTimePayments().isEmpty());
    assertNotNull(mortgage.homeSale());
    var second = profiles.createDemo();
    assertEquals("Test / Demo 2", second.name());
    assertNotEquals(sample.id(), second.id());
  }
}
