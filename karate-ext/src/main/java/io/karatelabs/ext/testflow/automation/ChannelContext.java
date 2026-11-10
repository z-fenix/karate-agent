package io.karatelabs.ext.testflow.automation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Explicitly supplied context for a channel capability check.
 *
 * <p>It carries only protocol assets, target evidence, extension availability and secret
 * <em>references</em>. Raw secret values are rejected so a capability probe can never leak
 * credentials into manifests, logs or evidence. Absence of an asset or extension is expressed by
 * omission, never by guessing from the environment.</p>
 */
public record ChannelContext(
   Map<String, Object> protocolAssets,
   Map<String, Object> targetEvidence,
   Set<String> availableExtensions,
   List<String> secretReferences
) {

   private static final Pattern SECRET_REFERENCE =
      Pattern.compile("secret://[A-Za-z0-9][A-Za-z0-9._:/@-]{0,240}");
   private static final Pattern JWT =
      Pattern.compile("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
   private static final List<String> RAW_SECRET_PREFIXES = List.of(
      "Bearer ", "Basic ", "sk-", "sk_live_", "sk_test_", "pk_live_", "pk_test_",
      "AKIA", "ASIA", "ghp_", "gho_", "ghu_", "ghs_", "github_pat_",
      "xoxb-", "xoxp-", "xoxa-", "xoxr-", "xoxs-", "AIza", "ya29.", "-----BEGIN ");

   public ChannelContext {
      protocolAssets = freezeMap(Objects.requireNonNull(protocolAssets, "protocolAssets"));
      targetEvidence = freezeMap(Objects.requireNonNull(targetEvidence, "targetEvidence"));

      Set<String> extensions = new TreeSet<>();
      for (String extension : Objects.requireNonNull(availableExtensions, "availableExtensions")) {
         extensions.add(required("available extension", extension));
      }
      availableExtensions = Collections.unmodifiableSet(extensions);

      List<String> references = new ArrayList<>(
         Objects.requireNonNull(secretReferences, "secretReferences"));
      for (String reference : references) {
         if (reference == null || !SECRET_REFERENCE.matcher(reference).matches()) {
            throw new IllegalArgumentException(
               "secretReferences must be explicit secret:// references, not secret values: "
                  + reference);
         }
      }
      secretReferences = List.copyOf(references);
   }

   public static ChannelContext empty() {
      return new ChannelContext(Map.of(), Map.of(), Set.of(), List.of());
   }

   /**
    * Strict, shared raw-secret recognition used by channels and candidate-source validation.
    * Returns true for a value that is itself a recognized raw credential shape.
    */
   public static boolean isRecognizedRawSecret(String value) {
      return looksLikeRawSecret(value);
   }

   /**
    * Scans text for any recognized raw credential shape, including embedded values. This is the
    * same recognition used by {@link #ChannelContext} construction; channels must not keep a
    * narrower duplicate list.
    */
   public static boolean containsRawSecret(String text) {
      if (text == null || text.isEmpty()) {
         return false;
      }
      if (looksLikeRawSecret(text)) {
         return true;
      }
      for (String prefix : RAW_SECRET_PREFIXES) {
         if (text.contains(prefix)) {
            return true;
         }
      }
      return JWT.matcher(text).find() || text.contains("PRIVATE KEY-----");
   }

   /** True only for an explicit {@code secret://...} reference. */
   public static boolean isExplicitSecretReference(String value) {
      return value != null && SECRET_REFERENCE.matcher(value).matches();
   }

   public static ChannelContext of(Map<String, Object> protocolAssets,
                                   Map<String, Object> targetEvidence,
                                   Set<String> availableExtensions,
                                   List<String> secretReferences) {
      return new ChannelContext(protocolAssets, targetEvidence, availableExtensions,
         secretReferences);
   }

   /** True when no extension is required, or the explicitly supplied set contains it. */
   public boolean extensionAvailable(String extension) {
      if (extension == null || extension.isBlank()) {
         return true;
      }
      return availableExtensions.contains(extension);
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static Map<String, Object> freezeMap(Map<String, Object> input) {
      Map<String, Object> copy = new LinkedHashMap<>();
      for (Map.Entry<String, Object> entry : input.entrySet()) {
         String key = required("protocol asset key", entry.getKey());
         rejectSecretKeyedValue(key, entry.getValue());
         copy.put(key, freeze(entry.getValue()));
      }
      return Collections.unmodifiableMap(copy);
   }

   private static Object freeze(Object value) {
      if (value instanceof Map<?, ?> map) {
         Map<String, Object> copy = new LinkedHashMap<>();
         for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            rejectSecretKeyedValue(key, entry.getValue());
            copy.put(key, freeze(entry.getValue()));
         }
         return Collections.unmodifiableMap(copy);
      }
      if (value instanceof List<?> list) {
         List<Object> copy = new ArrayList<>();
         for (Object item : list) {
            rejectRawSecret(item);
            copy.add(freeze(item));
         }
         return Collections.unmodifiableList(copy);
      }
      if (value instanceof Set<?> set) {
         Set<Object> copy = new LinkedHashSet<>();
         for (Object item : set) {
            rejectRawSecret(item);
            copy.add(freeze(item));
         }
         return Collections.unmodifiableSet(copy);
      }
      if (value instanceof String text) {
         rejectRawSecret(text);
      }
      return value;
   }

   private static void rejectSecretKeyedValue(String key, Object value) {
      if (value instanceof String text && isSecretKey(key) && !text.startsWith("secret://")) {
         throw new IllegalArgumentException(
            "assets under secret-shaped key '" + key + "' must be secret:// references");
      }
   }

   private static void rejectRawSecret(Object value) {
      if (value instanceof String text && looksLikeRawSecret(text)) {
         throw new IllegalArgumentException(
            "raw secret value is not allowed; supply an explicit secret:// reference");
      }
   }

   private static boolean isSecretKey(String key) {
      String normalized = key.toLowerCase(Locale.ROOT).replace('-', '_');
      return normalized.equals("secret") || normalized.equals("secrets")
         || normalized.endsWith("_secret")
         || normalized.equals("password") || normalized.equals("passwd")
         || normalized.equals("token") || normalized.endsWith("_token")
         || normalized.equals("api_key") || normalized.equals("apikey")
         || normalized.endsWith("_api_key") || normalized.endsWith("_apikey")
         || normalized.equals("authorization")
         || normalized.equals("credential") || normalized.equals("credentials")
         || normalized.equals("private_key");
   }

   private static boolean looksLikeRawSecret(String text) {
      if (text.startsWith("secret://")) {
         return false;
      }
      for (String prefix : RAW_SECRET_PREFIXES) {
         if (text.startsWith(prefix)) {
            return true;
         }
      }
      return JWT.matcher(text).matches() || text.contains("PRIVATE KEY-----");
   }
}
