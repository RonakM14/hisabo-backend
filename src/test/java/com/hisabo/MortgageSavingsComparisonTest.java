package com.hisabo;

import static com.hisabo.MortgageCalculatorTest.n;
import static org.junit.jupiter.api.Assertions.*;

import com.hisabo.mortgage.*;
import com.hisabo.mortgage.Mortgage.*;
import com.hisabo.profile.*;
import com.hisabo.storage.XmlLedgerStore;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MortgageSavingsComparisonTest {
  @TempDir Path root;

  Loan loan() {
    return new Loan(
        LocalDate.of(2024, 1, 16),
        LocalDate.of(2026, 10, 1),
        n("307462.87"),
        n("6.625"),
        InterestConvention.MONTHLY,
        PaymentMode.PAYMENT,
        n("2189.86"),
        null,
        n("585.42"));
  }

  Scenario scenario(boolean added, String total) {
    var entries = new ArrayList<OneTimePayment>();
    for (int day : new int[] {5, 7, 15, 21, 28})
      entries.add(new OneTimePayment(new UUID(0, day), LocalDate.of(2026, 10, day), n("2000")));
    entries.add(new OneTimePayment(new UUID(1, 4), LocalDate.of(2026, 11, 4), n("2000.07")));
    if (added)
      entries.add(new OneTimePayment(new UUID(1, 10), LocalDate.of(2026, 11, 10), n("2000.04")));
    return new Scenario(
        n("500"),
        "2026-11",
        n("0"),
        null,
        entries,
        List.of(),
        List.of(new PrincipalOverride("2026-11", n(total))));
  }

  @Test
  void addedPaymentIncreasesSavingsAgainstTheSameUndatedPlan() {
    var before = MortgageCalculator.analyze(loan(), scenario(false, "2000.07"), List.of());
    var after = MortgageCalculator.analyze(loan(), scenario(true, "4000.11"), List.of());
    assertEquals(
        before.accelerated().interest().add(before.oneTimeImpact().interestSaved()),
        after.accelerated().interest().add(after.oneTimeImpact().interestSaved()));
    assertTrue(
        after.oneTimeImpact().interestSaved().compareTo(before.oneTimeImpact().interestSaved())
            > 0);
    assertTrue(after.interestSaved().compareTo(before.interestSaved()) > 0);
    assertEquals(n("14000.11"), after.oneTimeImpact().applied());
    assertTrue(
        after.oneTimeImpact().payments().stream()
            .allMatch(p -> p.status() == PaymentStatus.APPLIED));
    assertEquals(n("292915.14"), after.oneTimeImpact().payments().getLast().balanceAfter());
  }

  @Test
  void apiPreviewSaveReloadAndWorkbookUseTheSameAdjustedTotalAndSavings() throws Exception {
    var profiles =
        new ProfileService(
            root.toString(), new XmlLedgerStore(root.toString()), new ExcelLedgerWriter());
    var profile = profiles.create("Savings check", ProfileService.Template.MORTGAGE);
    var service = new MortgageService(profiles);
    var initial = service.save(profile.id(), new PlanInput(0L, loan(), scenario(false, "2000.07")));
    var preview =
        service.preview(profile.id(), new PreviewInput(loan(), scenario(true, "2000.07")));
    assertEquals(n("14000.11"), preview.oneTimeImpact().applied());
    assertEquals(1, service.read(profile.id()).revision());
    var saved =
        service.save(
            profile.id(), new PlanInput(initial.revision(), loan(), scenario(true, "2000.07")));
    assertEquals(n("4000.11"), saved.scenario().principalOverrides().getFirst().amount());
    assertEquals(preview, saved.analysis());
    assertEquals(saved.analysis(), new MortgageService(profiles).read(profile.id()).analysis());
    try (var book =
        new XSSFWorkbook(new ByteArrayInputStream(service.download(profile.id()).bytes()))) {
      assertEquals(
          saved.analysis().oneTimeImpact().interestSaved().doubleValue(),
          book.getSheet("Mortgage overview").getRow(16).getCell(4).getNumericCellValue());
    }
  }

  @Test
  void frontendAdjustedTotalIsNotAddedAgainAndExplicitMonthlyEditsRemainRespected() {
    var old = scenario(false, "2500.07");
    var adjusted = MortgageEscrow.syncDatedChanges(loan(), old, loan(), scenario(true, "4500.11"));
    assertEquals(n("4500.11"), adjusted.principalOverrides().getFirst().amount());
    var apiAdjusted =
        MortgageEscrow.syncDatedChanges(loan(), old, loan(), scenario(true, "2500.07"));
    assertEquals(n("4500.11"), apiAdjusted.principalOverrides().getFirst().amount());
    var manual = MortgageEscrow.syncDatedChanges(loan(), old, loan(), scenario(false, "1000"));
    assertEquals(n("1000"), manual.principalOverrides().getFirst().amount());
  }
}
