package com.hisabo;

import static org.junit.jupiter.api.Assertions.*;

import com.hisabo.merchant.MerchantCatalog;
import com.hisabo.merchant.MerchantPreferences;
import com.hisabo.profile.ExcelLedgerWriter;
import com.hisabo.profile.ProfileService;
import com.hisabo.storage.XmlLedgerStore;
import java.nio.file.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MerchantCatalogTest {
  @TempDir Path root;

  @Test
  void previewDoesNotWriteAndApplyLoadsNewMerchantsAfterRestart() throws Exception {
    var catalog = new MerchantCatalog(root.toString());
    assertEquals(10342, catalog.search("").size());
    assertEquals(
        427, catalog.search("").stream().filter(merchant -> merchant.logo() != null).count());
    assertEquals(
        "heb",
        catalog.search("heb").stream()
            .filter(m -> m.id().equals("heb"))
            .findFirst()
            .orElseThrow()
            .id());
    assertEquals(4208, catalog.search("").stream().filter(m -> m.id().startsWith("fdic-")).count());
    assertEquals("chase", catalog.search("JPMorgan Chase").getFirst().id());
    assertEquals("fidelity", catalog.search("fidelity netbenefits").getFirst().id());
    assertEquals("geico", catalog.search("government employees insurance company").getFirst().id());
    assertEquals(5435, catalog.search("").stream().filter(m -> m.id().startsWith("cms-")).count());
    assertEquals("cms-010001", catalog.search("southeast health medical center").getFirst().id());
    assertEquals("openai", catalog.search("chatgpt").getFirst().id());
    assertEquals("amc-theatres", catalog.search("amc stubs").getFirst().id());
    assertTrue(catalog.logo("github").isPresent());
    assertTrue(catalog.logo("costco").isPresent());
    assertTrue(catalog.logo("shoprite").isPresent());
    assertTrue(catalog.logo("marriott").isPresent());
    assertTrue(catalog.logo("courtyard").isPresent());
    assertEquals("hampton", catalog.search("hampton inn").getFirst().id());
    assertEquals("holiday-inn-express", catalog.search("holiday inn exp").getFirst().id());
    assertTrue(catalog.logo("hyatt-place").isPresent());
    assertEquals("instacart", catalog.search("instacart com").getFirst().id());
    assertEquals("ubereats", catalog.search("ubereats").getFirst().id());
    assertTrue(catalog.logo("starbucks").isPresent());
    Path file = workbook("local-cafe", "Local Café", "TST Local Café", "local-cafe.png");
    var preview = catalog.importWorkbook(file, false);
    assertEquals("local-cafe", preview.added().getFirst().id());
    assertEquals(1, preview.warnings().size());
    assertFalse(Files.exists(root.resolve("merchant-catalog.json")));
    catalog.importWorkbook(file, true);
    var reloaded = new MerchantCatalog(root.toString());
    assertEquals("local-cafe", reloaded.search("local cafe").getFirst().id());
    assertNull(reloaded.search("local cafe").getFirst().logo());
    assertEquals(10343, reloaded.search("").size());
  }

  @Test
  void rejectsConflictingAliasesAndUnsafeLogoPathsBeforeWriting() throws Exception {
    var catalog = new MerchantCatalog(root.toString());
    assertThrows(
        IllegalArgumentException.class,
        () -> catalog.importWorkbook(workbook("cafe", "Cafe", "STARBUCKS", ""), true));
    assertThrows(
        IllegalArgumentException.class,
        () -> catalog.importWorkbook(workbook("cafe", "Cafe", "", "../logo.png"), true));
    assertFalse(Files.exists(root.resolve("merchant-catalog.json")));
  }

  @Test
  void choicesPersistPerProfileAndStaleWritesCannotOverwriteThem() {
    var profiles =
        new ProfileService(
            root.toString(), new XmlLedgerStore(root.toString()), new ExcelLedgerWriter());
    var other = profiles.create("Other", ProfileService.Template.BUDGET);
    var service = new MerchantPreferences(profiles);
    var settings =
        new MerchantPreferences.Settings(
            0,
            List.of(new MerchantPreferences.Custom("local-cafe", "Local Café", null)),
            Map.of("local cafe", "local-cafe"),
            Map.of("tx-1", "local-cafe"));
    var saved = service.save("default", settings);
    assertEquals(1, saved.revision());
    assertEquals(saved, new MerchantPreferences(profiles).get("default"));
    assertTrue(service.get(other.id()).aliases().isEmpty());
    assertThrows(XmlLedgerStore.ConflictException.class, () -> service.save("default", settings));
  }

  private Path workbook(String... values) throws Exception {
    Path path = root.resolve("input.xlsx");
    try (var book = new XSSFWorkbook()) {
      var sheet = book.createSheet("Merchants");
      var header = sheet.createRow(0);
      var entry = sheet.createRow(1);
      var labels = List.of("Merchant ID", "Display name", "Aliases", "Logo file");
      for (int i = 0; i < labels.size(); i++) {
        header.createCell(i).setCellValue(labels.get(i));
        entry.createCell(i).setCellValue(values[i]);
      }
      try (var out = Files.newOutputStream(path)) {
        book.write(out);
      }
    }
    return path;
  }
}
