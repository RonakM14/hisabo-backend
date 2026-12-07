package com.hisabo.merchant;

import com.hisabo.profile.ProfileService;
import com.hisabo.storage.XmlLedgerStore.ConflictException;
import com.hisabo.storage.XmlLedgerStore.StorageException;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public final class MerchantPreferences {
  public record Custom(String id, String name, String logo) {}

  public record Settings(
      long revision,
      List<Custom> custom,
      Map<String, String> aliases,
      Map<String, String> transactions) {}

  private final ObjectMapper json = new ObjectMapper();
  private final ProfileService profiles;

  public MerchantPreferences(ProfileService profiles) {
    this.profiles = profiles;
  }

  public Settings get(String profile) {
    return profiles.withProfile(
        profile, (dir, name) -> read(dir.resolve("merchant-settings.json")));
  }

  public Settings save(String profile, Settings input) {
    validate(input);
    return profiles.withProfile(
        profile,
        (dir, name) -> {
          Path file = dir.resolve("merchant-settings.json");
          var previous = read(file);
          if (previous.revision() != input.revision())
            throw new ConflictException(
                "Merchant settings changed in another browser. Refresh and try again.");
          var next =
              new Settings(
                  previous.revision() + 1, input.custom(), input.aliases(), input.transactions());
          try {
            MerchantCatalog.write(file, next);
          } catch (IOException e) {
            throw new StorageException("Could not save merchant settings.", e);
          }
          return next;
        });
  }

  private Settings read(Path file) {
    if (!Files.exists(file)) return new Settings(0, List.of(), Map.of(), Map.of());
    try {
      return json.readValue(Files.readAllBytes(file), Settings.class);
    } catch (Exception e) {
      throw new StorageException("Could not read merchant settings.", e);
    }
  }

  private static void validate(Settings input) {
    if (input.custom() == null
        || input.aliases() == null
        || input.transactions() == null
        || input.custom().size() > 500
        || input.aliases().size() > 10000
        || input.transactions().size() > 25000)
      throw new IllegalArgumentException("Invalid merchant settings or catalog limit exceeded.");
    var ids = new HashSet<String>();
    long logoSize = 0;
    for (var merchant : input.custom()) {
      if (merchant == null
          || !validId(merchant.id())
          || !ids.add(merchant.id())
          || merchant.name() == null
          || merchant.name().isBlank()
          || merchant.name().length() > 100)
        throw new IllegalArgumentException("Invalid custom merchant.");
      String logo = merchant.logo();
      if (logo != null) {
        logoSize += logo.length();
        if (logo.length() > 90000
            || logoSize > 4_000_000
            || !logo.matches("data:image/(webp|png|jpeg);base64,[A-Za-z0-9+/]+={0,2}"))
          throw new IllegalArgumentException("Invalid custom logo or logo storage limit exceeded.");
      }
    }
    for (var map : List.of(input.aliases(), input.transactions()))
      if (map.entrySet().stream()
          .anyMatch(
              e -> e.getKey().isBlank() || e.getKey().length() > 300 || !validId(e.getValue())))
        throw new IllegalArgumentException("Invalid merchant match.");
  }

  private static boolean validId(String id) {
    return id != null && id.matches("[a-z0-9][a-z0-9-]{0,63}");
  }
}
