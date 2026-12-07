package com.hisabo.api;

import com.hisabo.merchant.MerchantCatalog;
import com.hisabo.merchant.MerchantPreferences;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class MerchantController {
  private final MerchantCatalog catalog;
  private final MerchantPreferences preferences;

  public MerchantController(MerchantCatalog catalog, MerchantPreferences preferences) {
    this.catalog = catalog;
    this.preferences = preferences;
  }

  @GetMapping("/merchants")
  public List<MerchantCatalog.Merchant> search(@RequestParam(defaultValue = "") String q) {
    if (q.length() > 160) throw new IllegalArgumentException("Merchant search is too long.");
    return catalog.search(q);
  }

  @GetMapping("/merchants/{id}/logo")
  public ResponseEntity<Resource> logo(@PathVariable String id) {
    return catalog
        .logo(id)
        .map(
            logo ->
                ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(logo.contentType()))
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", "default-src 'none'; sandbox")
                    .cacheControl(CacheControl.noCache())
                    .body(logo.resource()))
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @GetMapping("/profiles/{profile}/merchant-settings")
  public MerchantPreferences.Settings settings(@PathVariable String profile) {
    return preferences.get(profile);
  }

  @PutMapping("/profiles/{profile}/merchant-settings")
  public MerchantPreferences.Settings save(
      @PathVariable String profile, @RequestBody MerchantPreferences.Settings settings) {
    return preferences.save(profile, settings);
  }
}
