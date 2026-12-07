package com.hisabo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class HisaboApplication {
  public static void main(String[] args) throws java.io.IOException {
    if (args.length > 0 && args[0].equals("merchant-import")) {
      if (args.length < 2 || args.length > 3 || (args.length == 3 && !args[2].equals("--apply")))
        throw new IllegalArgumentException("Usage: merchant-import workbook.xlsx [--apply]");
      var catalog =
          new com.hisabo.merchant.MerchantCatalog(
              System.getenv().getOrDefault("LEDGER_DATA_DIR", "./data"));
      var result = catalog.importWorkbook(java.nio.file.Path.of(args[1]), args.length == 3);
      System.out.println(
          new tools.jackson.databind.ObjectMapper()
              .writerWithDefaultPrettyPrinter()
              .writeValueAsString(result));
      System.out.println(
          args.length == 3
              ? "Catalog saved. Restart Hisabo to load it."
              : "Preview only. Run with --apply to save.");
      return;
    }
    SpringApplication.run(HisaboApplication.class, args);
  }
}
