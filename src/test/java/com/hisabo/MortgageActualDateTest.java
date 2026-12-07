package com.hisabo;

import static com.hisabo.MortgageCalculatorTest.n;
import static org.junit.jupiter.api.Assertions.*;

import com.hisabo.mortgage.*;
import com.hisabo.mortgage.Mortgage.*;
import com.hisabo.profile.*;
import com.hisabo.storage.XmlLedgerStore;
import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MortgageActualDateTest {
  @TempDir Path root;

  static Loan loan() {
    return new Loan(
        LocalDate.of(2020, 1, 1),
        LocalDate.of(2026, 10, 1),
        n("300000"),
        n("6"),
        InterestConvention.MONTHLY,
        PaymentMode.PAYMENT,
        n("2200"),
        null,
        n("600"));
  }

  static Scenario scenario(List<PrincipalOverride> overrides) {
    return new Scenario(
        n("500"),
        "2026-11",
        n("0"),
        null,
        List.of(
            new OneTimePayment(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                LocalDate.of(2026, 10, 15),
                n("10000"))),
        List.of(),
        overrides);
  }

  @Test
  void octoberPaymentReducesNovemberOpeningBalanceAndInterestWithoutShiftingMonth() {
    var a = MortgageCalculator.analyze(loan(), scenario(List.of()), List.of());
    var october = a.housing().months().getFirst();
    assertEquals(LocalDate.of(2026, 10, 15), october.date());
    assertEquals(n("10000.00"), october.extraPrincipal());
    assertEquals(n("290000.00"), october.balance());
    assertEquals(n("0.00"), october.escrow());
    var nov =
        a.accelerated().payments().stream().filter(p -> p.number() == 1).findFirst().orElseThrow();
    assertEquals(n("290000.00"), nov.openingBalance());
    // Monthly statement interest: 290,000 * .005 = 1,450.00.
    assertEquals(n("1450.00"), nov.interest());
    assertEquals(n("500.00"), nov.extraPrincipal());
    assertEquals(n("288750.00"), nov.balance());
    assertEquals(
        LocalDate.of(2026, 10, 15), a.oneTimeImpact().payments().getFirst().applicationDate());
    assertTrue(a.interestSaved().signum() > 0);
    assertEquals(2, a.housing().years().getFirst().payments());
    assertEquals(
        a.accelerated().extraPrincipal(),
        a.housing().months().stream()
            .map(HousingMonth::extraPrincipal)
            .reduce(n("0.00"), java.math.BigDecimal::add));
  }

  @Test
  void octoberTotalIsEditableAndNeverChangesNovemberRecurringExtra() {
    var a =
        MortgageCalculator.analyze(
            loan(), scenario(List.of(new PrincipalOverride("2026-10", n("12000")))), List.of());
    assertEquals(n("12000.00"), a.housing().months().getFirst().extraPrincipal());
    assertEquals(n("288000.00"), a.housing().months().getFirst().balance());
    var nov =
        a.accelerated().payments().stream().filter(p -> p.number() == 1).findFirst().orElseThrow();
    assertEquals(n("288000.00"), nov.openingBalance());
    assertEquals(n("1440.00"), nov.interest());
    assertEquals(n("500.00"), nov.extraPrincipal());
    var zero =
        MortgageCalculator.analyze(
            loan(), scenario(List.of(new PrincipalOverride("2026-10", n("0")))), List.of());
    assertEquals(n("0.00"), zero.housing().months().getFirst().extraPrincipal());
    assertEquals(n("300000.00"), zero.housing().months().getFirst().balance());
    assertEquals(PaymentStatus.NOT_APPLIED, zero.oneTimeImpact().payments().getFirst().status());
  }

  @Test
  void earlyPayoffSettlesOnlyAccruedInterestAndCapsPrincipal() {
    var l =
        new Loan(
            loan().startDate(),
            loan().balanceDate(),
            n("1000"),
            n("12"),
            InterestConvention.MONTHLY,
            PaymentMode.PAYMENT,
            n("200"),
            null,
            n("50"));
    var s =
        new Scenario(
            n("0"),
            null,
            n("0"),
            null,
            List.of(new OneTimePayment(UUID.randomUUID(), LocalDate.of(2026, 10, 16), n("5000"))));
    var a = MortgageCalculator.analyze(l, s, List.of());
    assertEquals(LocalDate.of(2026, 10, 16), a.accelerated().payoffDate());
    assertEquals(n("1000.00"), a.accelerated().extraPrincipal());
    assertEquals(n("4.84"), a.accelerated().interest());
    assertEquals(n("1004.84"), a.accelerated().totalPaid());
    assertEquals(n("0.00"), a.housing().escrowTotal());
  }

  @Test
  void reloadAndExcelRetainActualMonthAndExportCorrectBalances() throws Exception {
    var profiles =
        new ProfileService(
            root.toString(), new XmlLedgerStore(root.toString()), new ExcelLedgerWriter());
    var profile = profiles.create("Date check", ProfileService.Template.MORTGAGE);
    var service = new MortgageService(profiles);
    var v = service.save(profile.id(), new PlanInput(0L, loan(), scenario(List.of())));
    assertTrue(v.supportsActualPaymentDates());
    assertEquals(v.analysis(), service.read(profile.id()).analysis());
    try (var book =
        new XSSFWorkbook(new ByteArrayInputStream(service.download(profile.id()).bytes()))) {
      var sheet = book.getSheet("Monthly housing payments");
      assertEquals(
          LocalDate.of(2026, 10, 15),
          sheet.getRow(4).getCell(0).getLocalDateTimeCellValue().toLocalDate());
      assertEquals(10000, sheet.getRow(4).getCell(2).getNumericCellValue());
      assertEquals(290000, sheet.getRow(4).getCell(5).getNumericCellValue());
      assertEquals(500, sheet.getRow(5).getCell(2).getNumericCellValue());
      assertEquals(288750.00, sheet.getRow(5).getCell(5).getNumericCellValue());
    }
  }

  @Test
  void checkedLenderStatementMatchesOctoberExtrasAndNovemberPayment() {
    var l =
        new Loan(
            LocalDate.of(2024, 1, 16),
            LocalDate.of(2026, 10, 1),
            n("307462.87"),
            n("6.625"),
            InterestConvention.MONTHLY,
            PaymentMode.PAYMENT,
            n("2189.86"),
            null,
            n("585.42"));
    var extras = new ArrayList<OneTimePayment>();
    for (int day : new int[] {5, 7, 15, 21, 28})
      extras.add(new OneTimePayment(UUID.randomUUID(), LocalDate.of(2026, 10, day), n("2000")));
    extras.add(new OneTimePayment(UUID.randomUUID(), LocalDate.of(2026, 11, 4), n("2000.07")));
    var s =
        new Scenario(
            n("500"),
            "2026-11",
            n("0"),
            null,
            extras,
            List.of(),
            List.of(new PrincipalOverride("2026-11", n("2000.07"))));
    var a = MortgageCalculator.analyze(l, s, List.of());
    var november =
        a.accelerated().payments().stream().filter(p -> p.number() == 1).findFirst().orElseThrow();
    assertEquals(n("1642.24"), november.interest());
    assertEquals(n("547.62"), november.scheduledPrincipal());
    assertEquals(n("296915.25"), november.balance());
    assertEquals(
        n("294915.18"),
        a.housing().months().stream()
            .filter(m -> m.date().getMonthValue() == 11 && m.date().getYear() == 2026)
            .findFirst()
            .orElseThrow()
            .balance());
  }
}
