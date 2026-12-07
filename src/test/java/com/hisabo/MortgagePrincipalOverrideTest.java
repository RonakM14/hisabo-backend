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

class MortgagePrincipalOverrideTest {
  @TempDir Path root;
  static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

  static Scenario scenario(String amount) {
    return new Scenario(
        n("50"),
        "2026-11",
        n("0"),
        null,
        List.of(new OneTimePayment(ID, LocalDate.of(2026, 11, 5), n("200"))),
        List.of(),
        List.of(new PrincipalOverride("2026-11", n(amount))));
  }

  @Test
  void replacesCombinedTotalWithoutChangingLaterMonthsOrDatedRecords() {
    for (String amount : List.of("0", "30", "150", "300")) {
      var input = scenario(amount);
      var a = MortgageCalculator.analyze(MortgageEscrowTest.loan(), input, List.of());
      var first = a.housing().months().getFirst();
      assertEquals(n(amount).setScale(2), first.extraPrincipal());
      assertEquals(n("1100").subtract(n(amount)).setScale(2), first.balance());
      assertEquals(n("50.00"), a.housing().months().get(1).extraPrincipal());
      assertEquals(first.extraPrincipal(), a.housing().months().getFirst().extraPrincipal());
      assertEquals(ID, a.oneTimeImpact().payments().getFirst().id());
      assertEquals(n("200.00"), a.oneTimeImpact().requested());
      var undatedOnly =
          MortgageCalculator.analyze(
              MortgageEscrowTest.loan(),
              new Scenario(
                  n("50"),
                  "2026-11",
                  n("0"),
                  null,
                  List.of(),
                  List.of(),
                  List.of(
                      new PrincipalOverride("2026-11", n(amount).subtract(n("200")).max(n("0"))))),
              List.of());
      assertEquals(
          undatedOnly.accelerated().months() - a.accelerated().months(),
          a.oneTimeImpact().monthsSaved());
      assertEquals(
          undatedOnly.accelerated().interest().subtract(a.accelerated().interest()),
          a.oneTimeImpact().interestSaved());
      assertEquals(n("200"), input.oneTimePayments().getFirst().amount());
    }
  }

  @Test
  void capsAtRemainingPrincipalAndUpdatesInterestAndPayoff() {
    var a = MortgageCalculator.analyze(MortgageEscrowTest.loan(), scenario("5000"), List.of());
    assertEquals(n("1100.00"), a.housing().months().getFirst().extraPrincipal());
    assertEquals(n("0.00"), a.housing().months().getFirst().balance());
    assertEquals(1, a.accelerated().months());
    var loan = MortgageEscrowTest.loan();
    var interestLoan =
        new Loan(
            loan.startDate(),
            loan.balanceDate(),
            loan.balance(),
            n("12"),
            loan.interestConvention(),
            loan.paymentMode(),
            loan.monthlyPayment(),
            null,
            loan.monthlyEscrow());
    var with = MortgageCalculator.analyze(interestLoan, scenario("300"), List.of());
    var without = MortgageCalculator.analyze(interestLoan, scenario("0"), List.of());
    assertTrue(with.interestSaved().compareTo(without.interestSaved()) > 0);
    assertTrue(with.accelerated().months() < without.accelerated().months());
    assertTrue(with.oneTimeImpact().interestSaved().signum() > 0);
  }

  @Test
  void validatesAmountsMonthsAndDuplicates() {
    for (var entry :
        List.of(
            new PrincipalOverride("2026-10", n("0")),
            new PrincipalOverride("2026-13", n("1")),
            new PrincipalOverride("2026-1", n("1")),
            new PrincipalOverride("2076-11", n("1")),
            new PrincipalOverride("2026-11", n("-1")),
            new PrincipalOverride("2026-11", n("0.001")),
            new PrincipalOverride("2026-11", n("100000001")))) {
      var s = new Scenario(n("0"), null, n("0"), null, List.of(), List.of(), List.of(entry));
      assertThrows(
          IllegalArgumentException.class,
          () -> MortgageCalculator.analyze(MortgageEscrowTest.loan(), s, List.of()));
    }
    var e = new PrincipalOverride("2026-11", n("0"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MortgageCalculator.analyze(
                MortgageEscrowTest.loan(),
                new Scenario(n("0"), null, n("0"), null, List.of(), List.of(), List.of(e, e)),
                List.of()));
  }

  @Test
  void persistsExportsPreservesOmittedFieldsAndResets() throws Exception {
    var profiles =
        new ProfileService(
            root.toString(), new XmlLedgerStore(root.toString()), new ExcelLedgerWriter());
    var profile = profiles.create("Principal Home", ProfileService.Template.MORTGAGE);
    var service = new MortgageService(profiles);
    var saved =
        service.save(profile.id(), new PlanInput(0L, MortgageEscrowTest.loan(), scenario("300")));
    assertTrue(saved.supportsMonthlyPrincipal());
    assertNull(saved.workbookWarning());
    assertEquals(saved.analysis(), service.read(profile.id()).analysis());
    var old =
        new Scenario(n("50"), "2026-11", n("0"), null, scenario("300").oneTimePayments(), null);
    var retained = service.save(profile.id(), new PlanInput(1L, MortgageEscrowTest.loan(), old));
    assertEquals(saved.scenario().principalOverrides(), retained.scenario().principalOverrides());
    try (var book =
        new XSSFWorkbook(new ByteArrayInputStream(service.download(profile.id()).bytes()))) {
      assertEquals(
          300, book.getSheet("Principal overrides").getRow(4).getCell(1).getNumericCellValue());
      assertEquals(
          300,
          book.getSheet("Monthly housing payments").getRow(4).getCell(2).getNumericCellValue());
    }
    var reset =
        new Scenario(n("50"), "2026-11", n("0"), null, old.oneTimePayments(), List.of(), List.of());
    assertEquals(
        n("250.00"),
        service
            .save(profile.id(), new PlanInput(2L, MortgageEscrowTest.loan(), reset))
            .analysis()
            .housing()
            .months()
            .getFirst()
            .extraPrincipal());
    Path file = root.resolve("profiles").resolve(profile.id()).resolve("mortgage.xml");
    String legacy =
        Files.readString(file)
            .replace("schemaVersion=\"5\"", "schemaVersion=\"4\"")
            .replace("<extraPrincipalOverrides/>", "");
    Files.writeString(file, legacy);
    assertTrue(service.read(profile.id()).scenario().principalOverrides().isEmpty());
  }
}
