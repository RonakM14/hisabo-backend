package com.hisabo;

import static org.junit.jupiter.api.Assertions.*;

import com.hisabo.mortgage.*;
import com.hisabo.mortgage.Mortgage.*;
import com.hisabo.profile.*;
import com.hisabo.service.LedgerService.NotFoundException;
import com.hisabo.storage.XmlLedgerStore;
import com.hisabo.storage.XmlLedgerStore.ConflictException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProfileDeletionTest {
  @TempDir Path root;

  ProfileService service() {
    return new ProfileService(
        root.toString(), new XmlLedgerStore(root.toString()), new ExcelLedgerWriter());
  }

  @Test
  void deletionAndRestoreRetainMortgageLedgerAndExcelWithoutChangingFiles() throws Exception {
    var s = service();
    var home = s.create("Recoverable home", ProfileService.Template.MORTGAGE);
    var mortgage = new MortgageService(s);
    var plan =
        mortgage.save(home.id(), new PlanInput(0L, MortgageEscrowTest.loan(), Scenario.empty()));
    var ledger = s.year(home.id(), 2026);
    var files = new HashMap<Path, byte[]>();
    try (var paths = Files.walk(root.resolve("profiles").resolve(home.id()))) {
      for (var path : paths.filter(Files::isRegularFile).toList())
        files.put(path, Files.readAllBytes(path));
    }
    var remaining = s.deleteProfile(home.id(), home.name());
    assertTrue(remaining.stream().noneMatch(p -> p.id().equals(home.id())));
    assertEquals(home.id(), service().deletedProfiles().getFirst().id());
    for (var entry : files.entrySet())
      assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
    assertThrows(NotFoundException.class, () -> s.year(home.id(), 2026));
    assertThrows(NotFoundException.class, () -> s.download(home.id(), 2026));
    assertThrows(NotFoundException.class, () -> mortgage.read(home.id()));
    assertThrows(
        NotFoundException.class,
        () ->
            mortgage.save(
                home.id(), new PlanInput(1L, MortgageEscrowTest.loan(), Scenario.empty())));
    assertThrows(NotFoundException.class, () -> s.rename(home.id(), "Other"));
    assertThrows(NotFoundException.class, () -> s.deleteProfile(home.id(), home.name()));
    var restored = service().restoreProfile(home.id());
    assertEquals(home.id(), restored.id());
    assertEquals(ProfileService.Template.MORTGAGE, restored.template());
    assertTrue(service().deletedProfiles().isEmpty());
    for (var entry : files.entrySet())
      assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
    assertEquals(ledger.months(), s.year(home.id(), 2026).months());
    assertEquals(plan.loan(), mortgage.read(home.id()).loan());
    assertThrows(ConflictException.class, () -> s.restoreProfile(home.id()));
  }

  @Test
  void protectsDefaultAndRenamedProfilesAndRejectsUnregisteredPaths() {
    var s = service();
    s.profiles();
    assertThrows(IllegalArgumentException.class, () -> s.deleteProfile("default", "Personal"));
    var p = s.create("Family");
    s.rename(p.id(), "Household");
    assertThrows(ConflictException.class, () -> s.deleteProfile(p.id(), "Family"));
    assertTrue(s.deletedProfiles().isEmpty());
    for (var id : List.of("../..", "missing", UUID.randomUUID().toString())) {
      assertThrows(NotFoundException.class, () -> s.deleteProfile(id, "Family"));
      assertThrows(NotFoundException.class, () -> s.restoreProfile(id));
    }
    assertTrue(s.profiles().stream().anyMatch(profile -> profile.id().equals(p.id())));
  }

  @Test
  void restoresDoNotOverwriteProfilesWithReusedNamesAndRepeatDeletionWorks() {
    var s = service();
    var original = s.create("Travel");
    s.deleteProfile(original.id(), original.name());
    var other = s.create("Travel");
    assertThrows(ConflictException.class, () -> s.restoreProfile(original.id()));
    assertEquals(original.id(), s.deletedProfiles().getFirst().id());
    s.rename(other.id(), "Other travel");
    s.restoreProfile(original.id());
    s.rename(original.id(), "Trips");
    s.deleteProfile(original.id(), "Trips");
    assertEquals("Trips", service().deletedProfiles().getFirst().name());
    assertEquals("Trips", service().restoreProfile(original.id()).name());
  }
}
