package com.hisabo.merchant;

import java.io.*;
import java.nio.file.*;
import java.text.Normalizer;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public final class MerchantCatalog {
  public record Entry(String id, String name, List<String> aliases, String logoFile) {}

  public record Merchant(String id, String name, List<String> aliases, String logo) {}

  public record Preview(
      List<Entry> added, List<Entry> updated, int unchanged, List<String> warnings) {}

  private static final int MAX_MERCHANTS = 20_000;
  private static final ObjectMapper JSON = new ObjectMapper();
  private final Path root;
  private final Map<String, Entry> entries;

  public MerchantCatalog(@Value("${ledger.data-dir}") String root) throws IOException {
    this.root = Path.of(root);
    Path saved = this.root.resolve("merchant-catalog.json");
    if (Files.exists(saved)) {
      entries = index(Arrays.asList(JSON.readValue(Files.readAllBytes(saved), Entry[].class)));
    } else {
      try (var stream = MerchantCatalog.class.getResourceAsStream("/merchant-catalog.xlsx")) {
        entries = index(readWorkbook(stream));
      }
    }
  }

  public List<Merchant> search(String query) {
    String key = normalize(query);
    return entries.values().stream()
        .map(entry -> new SearchMatch(entry, relevance(entry, key)))
        .filter(match -> match.rank() < 3)
        .sorted(
            Comparator.comparingInt(SearchMatch::rank)
                .thenComparing(match -> match.entry().name(), String.CASE_INSENSITIVE_ORDER))
        .map(SearchMatch::entry)
        .map(
            e ->
                new Merchant(
                    e.id(),
                    e.name(),
                    e.aliases(),
                    logo(e).isPresent() ? "/api/merchants/" + e.id() + "/logo" : null))
        .toList();
  }

  private record SearchMatch(Entry entry, int rank) {}

  private static int relevance(Entry entry, String key) {
    if (key.isEmpty()) return 0;
    int rank = termRank(normalize(entry.name()), key);
    for (String alias : entry.aliases()) rank = Math.min(rank, termRank(normalize(alias), key));
    return rank;
  }

  private static int termRank(String value, String key) {
    if (value.equals(key)) return 0;
    if (value.startsWith(key)) return 1;
    return value.contains(key) ? 2 : 3;
  }

  public Optional<Logo> logo(String id) {
    Entry e = entries.get(id);
    return e == null ? Optional.empty() : logo(e);
  }

  public record Logo(org.springframework.core.io.Resource resource, String contentType) {}

  private Optional<Logo> logo(Entry entry) {
    String file = entry.logoFile();
    if (file.isEmpty()) return Optional.empty();
    String ext = file.substring(file.lastIndexOf('.') + 1);
    String mime =
        switch (ext) {
          case "svg" -> "image/svg+xml";
          case "png" -> "image/png";
          case "webp" -> "image/webp";
          default -> "image/jpeg";
        };
    if (!ext.equals("svg")) {
      Path logo = root.resolve("merchant-logos").resolve(file);
      if (Files.isRegularFile(logo, LinkOption.NOFOLLOW_LINKS))
        return Optional.of(
            new Logo(new org.springframework.core.io.FileSystemResource(logo), mime));
    }
    var bundled = new org.springframework.core.io.ClassPathResource("merchant-logos/" + file);
    return bundled.exists() ? Optional.of(new Logo(bundled, mime)) : Optional.empty();
  }

  public Preview importWorkbook(Path file, boolean apply) throws IOException {
    List<Entry> input;
    try (var stream = Files.newInputStream(file)) {
      input = readWorkbook(stream);
    }
    var merged = new LinkedHashMap<>(entries);
    var added = new ArrayList<Entry>();
    var updated = new ArrayList<Entry>();
    var warnings = new ArrayList<String>();
    int unchanged = 0;
    for (var entry : input) {
      var old = merged.put(entry.id(), entry);
      if (old == null) added.add(entry);
      else if (!entry.equals(old)) updated.add(entry);
      else unchanged++;
      if (!entry.logoFile().isEmpty() && logo(entry).isEmpty())
        warnings.add(
            entry.id() + ": missing logo " + entry.logoFile() + "; initials will be shown.");
    }
    index(merged.values());
    if (apply) write(root.resolve("merchant-catalog.json"), merged.values());
    return new Preview(added, updated, unchanged, warnings);
  }

  static void write(Path destination, Object value) throws IOException {
    Files.createDirectories(destination.getParent());
    Path temp = Files.createTempFile(destination.getParent(), ".merchants-", ".tmp");
    try {
      Files.write(temp, JSON.writeValueAsBytes(value));
      Files.move(
          temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  static String normalize(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFKD)
        .replaceAll("\\p{M}", "")
        .toLowerCase(Locale.ROOT)
        .replaceAll("[’']", "")
        .replaceAll("[^\\p{L}\\p{N}]+", " ")
        .strip();
  }

  private static Map<String, Entry> index(Collection<Entry> rows) {
    var result = new LinkedHashMap<String, Entry>();
    var aliases = new HashMap<String, String>();
    for (var row : rows) {
      if (!row.id().matches("[a-z0-9][a-z0-9-]{0,63}")
          || Set.of("automatic", "none", "custom").contains(row.id())
          || row.name().isBlank()
          || row.name().length() > 100
          || row.aliases().size() > 40
          || (!row.logoFile().isEmpty()
              && !row.logoFile().matches("[a-zA-Z0-9_-]{1,100}\\.(svg|png|jpg|jpeg|webp)")))
        throw new IllegalArgumentException("Invalid merchant fields for ID: " + row.id());
      if (result.putIfAbsent(row.id(), row) != null)
        throw new IllegalArgumentException("Duplicate merchant ID: " + row.id());
      var terms = new ArrayList<>(row.aliases());
      terms.add(row.name());
      for (String term : terms) {
        String key = normalize(term);
        if (key.isEmpty() || term.length() > 160)
          throw new IllegalArgumentException("Invalid alias for " + row.id());
        String other = aliases.putIfAbsent(key, row.id());
        if (other != null && !other.equals(row.id()))
          throw new IllegalArgumentException(
              "Duplicate name or alias: " + term + " (" + other + ", " + row.id() + ")");
      }
    }
    if (result.isEmpty() || result.size() > MAX_MERCHANTS)
      throw new IllegalArgumentException("Catalog must contain 1–20,000 merchants.");
    return Collections.unmodifiableMap(result);
  }

  private static List<Entry> readWorkbook(InputStream stream) throws IOException {
    try (var workbook = WorkbookFactory.create(stream)) {
      Sheet sheet = workbook.getSheet("Merchants");
      if (sheet == null || sheet.getLastRowNum() > MAX_MERCHANTS)
        throw new IllegalArgumentException(
            "Expected a Merchants sheet with at most 20,000 entries.");
      var headers = List.of("Merchant ID", "Display name", "Aliases", "Logo file");
      for (int i = 0; i < headers.size(); i++)
        if (!headers.get(i).equals(cell(sheet.getRow(0), i)))
          throw new IllegalArgumentException("Expected column " + (i + 1) + ": " + headers.get(i));
      var entries = new ArrayList<Entry>();
      for (int i = 1; i <= sheet.getLastRowNum(); i++) {
        Row row = sheet.getRow(i);
        String id = cell(row, 0), name = cell(row, 1), aliases = cell(row, 2), logo = cell(row, 3);
        if (id.isEmpty() && name.isEmpty() && aliases.isEmpty() && logo.isEmpty()) continue;
        entries.add(
            new Entry(
                id,
                name,
                Arrays.stream(aliases.split(";"))
                    .map(String::strip)
                    .filter(a -> !a.isEmpty())
                    .toList(),
                logo));
      }
      index(entries);
      return entries;
    }
  }

  private static String cell(Row row, int column) {
    Cell cell = row == null ? null : row.getCell(column);
    if (cell == null || cell.getCellType() == CellType.BLANK) return "";
    if (cell.getCellType() != CellType.STRING)
      throw new IllegalArgumentException(
          "Use plain text in row " + (row.getRowNum() + 1) + ", column " + (column + 1));
    return cell.getStringCellValue().strip();
  }
}
