package controllers;

import static com.google.common.base.Preconditions.checkNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.ImmutableSet;
import com.google.inject.Inject;
import com.typesafe.config.Config;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import models.SandboxInstance;
import play.data.DynamicForm;
import play.data.FormFactory;
import play.libs.Json;
import play.mvc.Controller;
import play.mvc.Http;
import play.mvc.Result;
import play.filters.csrf.AddCSRFToken;
import play.filters.csrf.RequireCSRFCheck;
import services.CreateSandboxRequest;
import services.PinAttemptLimiter;
import services.SandboxLifecycleConfig;
import services.SandboxService;
import services.UpdateSandboxRequest;
import views.sandboxes.PinGateView;
import views.sandboxes.PinGateViewModel;
import views.sandboxes.SandboxListView;
import views.sandboxes.SandboxListViewModel;

public class SandboxController extends Controller {

  private final SandboxService sandboxService;
  private final SandboxListView listView;
  private final PinGateView pinGateView;
  private final FormFactory formFactory;
  private final PinAttemptLimiter pinAttemptLimiter;
  private final Clock clock;
  /** Base domain for cookie scoping, e.g. "sandbox.civiform.dev". */
  private final String sandboxBaseDomain;
  /** Days after expiry before DestroyExpiredSandboxesJob automatically deletes a sandbox. */
  private final long autodeletionGraceDays;

  @Inject
  public SandboxController(
      SandboxService sandboxService,
      SandboxListView listView,
      PinGateView pinGateView,
      FormFactory formFactory,
      PinAttemptLimiter pinAttemptLimiter,
      Clock clock,
      Config config,
      SandboxLifecycleConfig sandboxLifecycleConfig) {
    this.sandboxService = checkNotNull(sandboxService);
    this.listView = checkNotNull(listView);
    this.pinGateView = checkNotNull(pinGateView);
    this.formFactory = checkNotNull(formFactory);
    this.pinAttemptLimiter = checkNotNull(pinAttemptLimiter);
    this.clock = checkNotNull(clock);
    this.sandboxBaseDomain = checkNotNull(config).getString("sandbox.domain");
    this.autodeletionGraceDays =
        checkNotNull(sandboxLifecycleConfig).getAutodeletionGraceDays();
  }

  /** GET /sandboxes — list all sandboxes (JSON or HTML). */
  @AddCSRFToken
  public CompletionStage<Result> index(Http.Request request) {
    // If redirected from status poll with ?ready=<id>, look up the sandbox name
    // and surface a success flash: "<City> demo is live!"
    String readyId = request.getQueryString("ready");

    return sandboxService.listSandboxes().thenCompose(sandboxes -> {
      if (isJsonRequest(request)) {
        return CompletableFuture.completedFuture(ok(Json.toJson(sandboxes)));
      }
      SandboxListViewModel model =
          SandboxListViewModel.of(sandboxes, autodeletionGraceDays, clock.instant());
      Result result = ok(listView.render(request, model)).as("text/html");

      if (readyId != null && !readyId.isEmpty()) {
        String cityName = sandboxes.stream()
            .filter(s -> readyId.equals(s.getId()))
            .map(SandboxInstance::getCityName)
            .findFirst()
            .orElse("Sandbox");
        result = result.flashing("success", cityName + " demo is live! 🚀");
      }
      return CompletableFuture.completedFuture(result);
    });
  }

  /**
   * POST /sandboxes — create a new sandbox.
   * Redirects back to the dashboard list with a flash banner (spec: "Demo provisioning initiated").
   */
  @RequireCSRFCheck
  public CompletionStage<Result> create(Http.Request request) {
    CreateSandboxRequest sandboxRequest = parseCreateRequest(request);

    // Server-side validation: reject blank/invalid required fields
    Optional<String> validationError = validateCreateRequest(sandboxRequest);
    if (validationError.isPresent()) {
      if (isJsonRequest(request)) {
        return CompletableFuture.completedFuture(
            badRequest(Json.newObject().put("error", validationError.get())));
      }
      return CompletableFuture.completedFuture(
          redirect(controllers.routes.SandboxController.index())
              .flashing("error", validationError.get()));
    }

    return sandboxService.createSandbox(sandboxRequest)
        .thenApply(instance -> {
          if (isJsonRequest(request)) {
            return created(Json.toJson(instance));
          }
          // Spec: redirect back to dashboard list with success flash
          return redirect(controllers.routes.SandboxController.index())
              .flashing("success", "Demo provisioning initiated. You'll be notified when the demo instance is ready.");
        });
  }

  /**
   * Validates a {@link CreateSandboxRequest} and returns the first error found, if any.
   *
   * <p>Checks: city name non-blank, subdomain non-blank + not reserved + valid chars, PIN exactly
   * 6 digits.
   * This is defense-in-depth — the browser wizard validates too, but direct POST callers
   * (curl, API clients) bypass client-side JS.
   */
  /**
   * Subdomains claimed by platform hostnames on {@code *.sandbox.civiform.dev} (e.g. the demo
   * landing page and Program Architect). Their ALB host-header rules have higher priority than
   * per-sandbox rules (priority >= 1000), so a sandbox using one of these names would be silently
   * unreachable. Matched case-insensitively. Keep in sync with RESERVED_SUBDOMAINS in
   * SandboxListView.html.
   */
  static final ImmutableSet<String> RESERVED_SUBDOMAINS =
      ImmutableSet.of("architect", "demo", "www", "api");

  static final String RESERVED_SUBDOMAIN_ERROR =
      "This subdomain is reserved. Choose a different one.";

  static boolean isReservedSubdomain(String subdomain) {
    return subdomain != null
        && RESERVED_SUBDOMAINS.contains(subdomain.trim().toLowerCase(Locale.ROOT));
  }

  private Optional<String> validateCreateRequest(CreateSandboxRequest req) {
    if (req.getCityName() == null || req.getCityName().isBlank()) {
      return Optional.of("City name is required.");
    }
    if (req.getSubdomain() == null || req.getSubdomain().isBlank()) {
      return Optional.of("Subdomain is required.");
    }
    if (isReservedSubdomain(req.getSubdomain())) {
      return Optional.of(RESERVED_SUBDOMAIN_ERROR);
    }
    if (!req.getSubdomain().matches("[a-z0-9]+(-[a-z0-9]+)*")) {
      return Optional.of("Subdomain must be lowercase letters, digits, and hyphens only.");
    }
    if (req.getPin() == null || !req.getPin().matches("[0-9]{6}")) {
      return Optional.of("PIN must be exactly 6 digits.");
    }
    return Optional.empty();
  }

  /**
   * Parses a {@link CreateSandboxRequest} from either a JSON body or an HTML form POST.
   * Centralises all field extraction and default-value logic in one place.
   */
  private CreateSandboxRequest parseCreateRequest(Http.Request request) {
    if (request.hasBody() && request.body().asJson() != null) {
      JsonNode json = request.body().asJson();
      String gaId  = json.has("googleAnalyticsId")  ? json.get("googleAnalyticsId").asText()  : null;
      String gaUrl = json.has("googleAnalyticsUrl") ? json.get("googleAnalyticsUrl").asText() : null;
      return CreateSandboxRequest.builder()
          .cityName(json.has("cityName")       ? json.get("cityName").asText()       : "")
          .subdomain(json.has("subdomain")     ? json.get("subdomain").asText()      : "")
          .pin(json.has("pin")                 ? json.get("pin").asText()            : "")
          .adminEmail(json.has("adminEmail")   ? json.get("adminEmail").asText()     : "")
          .expirationDays(json.has("expirationDays") ? json.get("expirationDays").asInt(30) : 30)
          .googleAnalyticsId(gaId  != null  && !gaId.isBlank()  ? gaId  : null)
          .googleAnalyticsUrl(gaUrl != null && !gaUrl.isBlank() ? gaUrl : null)
          .build();
    }

    DynamicForm form = formFactory.form().bindFromRequest(request);
    String gaId  = form.get("googleAnalyticsId");
    String gaUrl = form.get("googleAnalyticsUrl");
    String daysStr = form.get("expirationDays");
    int expirationDays = 30;
    try {
      if (daysStr != null && !daysStr.isBlank()) expirationDays = Integer.parseInt(daysStr.trim());
    } catch (NumberFormatException ignored) { /* keep default 30 */ }

    return CreateSandboxRequest.builder()
        .cityName(orDefault(form.get("cityName"),   ""))
        .subdomain(orDefault(form.get("subdomain"), ""))
        .pin(orDefault(form.get("pin"),             ""))
        .adminEmail(orDefault(form.get("adminEmail"), ""))
        .expirationDays(expirationDays)
        .googleAnalyticsId(gaId  != null && !gaId.isBlank()  ? gaId  : null)
        .googleAnalyticsUrl(gaUrl != null && !gaUrl.isBlank() ? gaUrl : null)
        .build();
  }

  /**
   * GET /sandboxes/:id/status — HTMX partial: status badge only, no layout wrapper.
   * Returns bare HTML that HTMX swaps in. Stops self-polling once
   * RUNNING or FAILED. Auto-navigates to sandbox list when RUNNING.
   */
  public CompletionStage<Result> statusFragment(Http.Request request, String id) {
    return sandboxService.getSandbox(id).thenApply(maybeSandbox -> {
      if (maybeSandbox.isEmpty()) {
        return notFound();
      }
      SandboxInstance sandbox = maybeSandbox.get();
      String status = sandbox.getStatus().name();
      boolean isRunning = "RUNNING".equals(status);
      boolean isFailed  = "FAILED".equals(status) || "DELETE_FAILED".equals(status);
      boolean isDeleted = "DELETED".equals(status);
      boolean isDone    = isRunning || isFailed || isDeleted;

      String badgeClass = isRunning ? "cf-badge-active"
          : isFailed ? "cf-badge-error"
          : "cf-badge-pending";

      String displayStatus = status;

      // When still provisioning, HTMX will replace this element every 3s
      String hxAttrs = isDone ? "" :
          " hx-get=\"/sandboxes/" + id + "/status\""
          + " hx-trigger=\"every 3s\""
          + " hx-swap=\"outerHTML\"";

      // Once running, redirect the whole page to the sandbox list with a success flash
      String redirectScript = isRunning
          ? "<script>window.location.href='/sandboxes?ready=" + id + "'</script>"
          : "";

      String html = "<span class=\"" + badgeClass + "\"" + hxAttrs + ">"
          + displayStatus + "</span>" + redirectScript;

      return ok(html).as("text/html");
    });
  }

  /** GET /sandboxes/:id/access — PIN gate page for prospects. */
  @AddCSRFToken
  public CompletionStage<Result> pinGate(Http.Request request, String id) {
    return sandboxService.getSandbox(id).thenApply(maybeSandbox -> {
      if (maybeSandbox.isEmpty()) {
        return notFound("Sandbox not found: " + id);
      }

      SandboxInstance sandbox = maybeSandbox.get();
      if (sandbox.getStatus() == models.SandboxStatus.DELETED
          || sandbox.getStatus() == models.SandboxStatus.DELETING
          || sandbox.getStatus() == models.SandboxStatus.STOPPED
          || (sandbox.getExpiresAt() != null && sandbox.getExpiresAt().isBefore(clock.instant()))) {
        return notFound("Sandbox not found or expired: " + id);
      }
      if (hasAccessCookie(request, id, sandbox.getAccessToken())) {
        return redirect(sandbox.getUrl());
      }

      PinGateViewModel model = PinGateViewModel.builder()
          .sandboxId(id)
          .cityName(sandbox.getCityName())
          .error(null)
          .build();
      return ok(pinGateView.render(request, model)).as("text/html");
    });
  }

  /**
   * POST /sandboxes/:id/access — validates the 6-digit PIN.
   *
   * <p>Correct PIN → sets HTTP-only {@code sb_access_<id>} cookie on
   * {@code .sandbox.civiform.dev} with the sandbox's secret access token as
   * the value. The cookie is checked by the ALB listener rule, so subsequent
   * direct visits to {@code city.sandbox.civiform.dev} are forwarded without
   * hitting the PIN gate again.
   *
   * <p>Wrong PIN → re-renders PIN gate with error. No cookie is set.
   *
   * <p>Guesses are limited per sandbox by {@link PinAttemptLimiter}. Once a sandbox is out of
   * guesses the PIN is not checked at all and the response is a 429 with {@code Retry-After}.
   */
  @RequireCSRFCheck
  public CompletionStage<Result> validateAccess(Http.Request request, String id) {
    DynamicForm form = formFactory.form().bindFromRequest(request);
    String pin = orDefault(form.get("pin"), "");

    Optional<Duration> retryAfter = pinAttemptLimiter.tryAttempt(id);
    if (retryAfter.isPresent()) {
      return sandboxService.getSandbox(id).thenApply(ms -> tooManyAttempts(request, id, ms, retryAfter.get()));
    }

    return sandboxService.validatePin(id, pin).thenCompose(maybeSandbox -> {
      if (maybeSandbox.isPresent()) {
        pinAttemptLimiter.clear(id);
        SandboxInstance sandbox = maybeSandbox.get();
        // Correct PIN — set HTTP-only access cookie with per-sandbox secret token
        Http.Cookie accessCookie = Http.Cookie.builder(accessCookieName(id), sandbox.getAccessToken())
            .withHttpOnly(true)
            .withSecure(true)
            .withSameSite(Http.Cookie.SameSite.LAX)
            .withDomain("." + sandboxBaseDomain)
            .withPath("/")
            .withMaxAge(java.time.Duration.ofDays(30))
            .build();

        return CompletableFuture.completedFuture(
            redirect(sandbox.getUrl()).withCookies(accessCookie));
      }
      // Wrong PIN — re-render gate with error, no cookie set
      return sandboxService.getSandbox(id).thenApply(ms -> {
        if (ms.isEmpty()) {
          // Not a real sandbox: don't let guessing random ids grow the limiter's map.
          pinAttemptLimiter.clear(id);
        }
        PinGateViewModel model = PinGateViewModel.builder()
            .sandboxId(id)
            .cityName(ms.map(SandboxInstance::getCityName).orElse(""))
            .error("Incorrect PIN. Please try again.")
            .build();
        return badRequest(pinGateView.render(request, model)).as("text/html");
      });
    });
  }



  private Result tooManyAttempts(
      Http.Request request, String id, Optional<SandboxInstance> sandbox, Duration retryAfter) {
    if (sandbox.isEmpty()) {
      pinAttemptLimiter.clear(id);
    }
    long seconds = Math.max(1, retryAfter.toSeconds());
    long minutes = Math.max(1, (seconds + 59) / 60);
    PinGateViewModel model = PinGateViewModel.builder()
        .sandboxId(id)
        .cityName(sandbox.map(SandboxInstance::getCityName).orElse(""))
        .error(
            "Too many incorrect attempts. Try again in "
                + minutes
                + (minutes == 1 ? " minute." : " minutes."))
        .build();
    return status(TOO_MANY_REQUESTS, pinGateView.render(request, model))
        .as("text/html")
        .withHeader(RETRY_AFTER, Long.toString(seconds));
  }

  /** POST /sandboxes/:id/delete — destroys a sandbox and redirects to list. */
  @RequireCSRFCheck
  public CompletionStage<Result> delete(Http.Request request, String id) {
    return sandboxService
        .getSandbox(id)
        .thenCompose(
            maybeSandbox -> {
              String cityName =
                  maybeSandbox.map(s -> s.getCityName()).orElse("sandbox");
              return sandboxService
                  .deleteSandbox(id)
                  .thenApply(
                      deleted -> {
                        if (isJsonRequest(request)) {
                          return ok(Json.newObject().put("deleted", deleted));
                        }
                        return redirect(controllers.routes.SandboxController.index())
                            .flashing("deleted", "Deleted demo for " + cityName + ".");
                      });
            });
  }


  /**
   * POST /sandboxes/:id/extend — extends sandbox expiry by {@code days} days.
   * Redirects back to the dashboard with the updated sandbox visible.
   */
  @RequireCSRFCheck
  public CompletionStage<Result> extend(Http.Request request, String id) {
    DynamicForm form = formFactory.form().bindFromRequest(request);
    String daysStr = orDefault(form.get("days"), "30");
    int days;
    try {
      days = Math.max(1, Math.min(90, Integer.parseInt(daysStr)));
    } catch (NumberFormatException e) {
      days = 30;
    }
    return sandboxService.extendSandbox(id, days).thenApply(maybeExtended -> {
      if (maybeExtended.isEmpty()) {
        return notFound("Sandbox not found or cannot be extended: " + id);
      }
      return redirect(controllers.routes.SandboxController.index())
          .flashing("success", "Demo extended and re-provisioning initiated.");
    });
  }

  /**
   * POST /sandboxes/:id/reprovision — re-runs Terraform against the existing sandbox state
   * without affecting database contents.
   */
  @RequireCSRFCheck
  public CompletionStage<Result> reprovision(Http.Request request, String id) {
    return sandboxService.reprovisionSandbox(id).thenApply(maybeReprovisioned -> {
      if (maybeReprovisioned.isEmpty()) {
        return notFound("Sandbox not found or cannot be re-provisioned: " + id);
      }
      SandboxInstance instance = maybeReprovisioned.get();
      if (isJsonRequest(request)) {
        return ok(Json.toJson(instance));
      }
      return redirect(controllers.routes.SandboxController.index())
          .flashing("success", "Re-provisioning initiated for " + instance.getCityName() + ".");
    });
  }

  /**
   * POST /sandboxes/:id/edit — updates sandbox settings (city name, Google Analytics ID,
   * expiration date, admin email, and CiviForm version) and triggers re-provisioning.
   */
  @RequireCSRFCheck
  public CompletionStage<Result> edit(Http.Request request, String id) {
    String cityName;
    String googleAnalyticsId;
    String expirationDateStr;
    String adminEmail;
    String civiformVersion;

    if (request.hasBody() && request.body().asJson() != null) {
      JsonNode json = request.body().asJson();
      cityName = json.has("cityName") ? json.get("cityName").asText().trim() : "";
      googleAnalyticsId =
          json.has("googleAnalyticsId") && !json.get("googleAnalyticsId").isNull()
              ? json.get("googleAnalyticsId").asText().trim()
              : "";
      expirationDateStr =
          json.has("expirationDate") ? json.get("expirationDate").asText().trim() : "";
      adminEmail = json.has("adminEmail") ? json.get("adminEmail").asText().trim() : "";
      civiformVersion =
          json.has("civiformVersion") ? json.get("civiformVersion").asText().trim() : "";
    } else {
      DynamicForm form = formFactory.form().bindFromRequest(request);
      cityName = orDefault(form.get("cityName"), "").trim();
      googleAnalyticsId = orDefault(form.get("googleAnalyticsId"), "").trim();
      expirationDateStr = orDefault(form.get("expirationDate"), "").trim();
      adminEmail = orDefault(form.get("adminEmail"), "").trim();
      civiformVersion = orDefault(form.get("civiformVersion"), "").trim();
    }

    Optional<String> validationError =
        validateEditRequest(cityName, expirationDateStr, adminEmail, civiformVersion);
    if (validationError.isPresent()) {
      if (isJsonRequest(request)) {
        return CompletableFuture.completedFuture(
            badRequest(Json.newObject().put("error", validationError.get())));
      }
      return CompletableFuture.completedFuture(
          redirect(controllers.routes.SandboxController.index())
              .flashing("error", validationError.get()));
    }

    LocalDate expirationDate = LocalDate.parse(expirationDateStr);
    Instant expiresAt = expirationDate.atTime(23, 59, 59).toInstant(ZoneOffset.UTC);

    UpdateSandboxRequest updateRequest =
        UpdateSandboxRequest.builder()
            .cityName(cityName)
            .googleAnalyticsId(googleAnalyticsId.isEmpty() ? null : googleAnalyticsId)
            .expiresAt(expiresAt)
            .adminEmail(adminEmail)
            .civiformVersion(civiformVersion)
            .build();

    return sandboxService
        .updateSandbox(id, updateRequest)
        .thenApply(
            maybeUpdated -> {
              if (maybeUpdated.isEmpty()) {
                return notFound("Sandbox not found or cannot be edited: " + id);
              }
              SandboxInstance instance = maybeUpdated.get();
              if (isJsonRequest(request)) {
                return ok(Json.toJson(instance));
              }
              return redirect(controllers.routes.SandboxController.index())
                  .flashing(
                      "success",
                      "Settings updated and re-provisioning initiated for "
                          + instance.getCityName()
                          + ".");
            });
  }

  private Optional<String> validateEditRequest(
      String cityName, String expirationDateStr, String adminEmail, String civiformVersion) {
    if (cityName == null || cityName.isBlank()) {
      return Optional.of("City name is required.");
    }
    if (cityName.length() > 200) {
      return Optional.of("City name must be at most 200 characters.");
    }
    if (expirationDateStr == null || expirationDateStr.isBlank()) {
      return Optional.of("Expiration date is required.");
    }
    try {
      LocalDate.parse(expirationDateStr);
    } catch (DateTimeParseException e) {
      return Optional.of("Expiration date must be in YYYY-MM-DD format.");
    }
    if (adminEmail != null
        && !adminEmail.isBlank()
        && !adminEmail.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
      return Optional.of("Please enter a valid admin notification email.");
    }
    if (civiformVersion == null || civiformVersion.isBlank()) {
      return Optional.of("CiviForm version is required.");
    }
    if (!civiformVersion.matches("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$")) {
      return Optional.of("CiviForm version must be a valid image tag.");
    }
    return Optional.empty();
  }


  private boolean isJsonRequest(Http.Request request) {
    return request.accepts("application/json") && !request.accepts("text/html");
  }



  private String orDefault(String value, String defaultValue) {
    return (value != null && !value.isBlank()) ? value : defaultValue;
  }

  /**
   * Returns the name of the HTTP-only access cookie for a given sandbox ID.
   * Format: {@code sb_access_<id>} with dashes replaced by underscores.
   * Example: {@code sb_access_sb_a1b2c3d4}
   */
  private static String accessCookieName(String sandboxId) {
    return "sb_access_" + sandboxId.replace("-", "_");
  }

  /**
   * Returns true if the request contains a valid access cookie for the given sandbox.
   * Validates the cookie value against the sandbox's secret access token.
   * Used by {@link #pinGate} to auto-bypass the PIN form for returning prospects.
   */
  private static boolean hasAccessCookie(
      Http.Request request, String sandboxId, String accessToken) {
    if (accessToken == null || accessToken.isEmpty()) {
      return false;
    }
    return request.cookie(accessCookieName(sandboxId))
        .map(c -> accessToken.equals(c.value()))
        .orElse(false);
  }
}
