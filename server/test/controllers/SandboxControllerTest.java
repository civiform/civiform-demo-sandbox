package controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static play.mvc.Http.Status.BAD_REQUEST;
import static play.mvc.Http.Status.NOT_FOUND;
import static play.mvc.Http.Status.OK;
import static play.mvc.Http.Status.SEE_OTHER;
import static play.mvc.Http.Status.TOO_MANY_REQUESTS;
import static play.test.Helpers.contentAsString;

import com.google.common.collect.ImmutableList;
import com.google.inject.AbstractModule;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import models.SandboxInstance;
import models.SandboxStatus;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import play.Application;
import play.inject.guice.GuiceApplicationBuilder;
import play.mvc.Http;
import play.mvc.Result;
import play.test.Helpers;
import play.test.WithApplication;
import services.SandboxService;
import services.UpdateSandboxRequest;

/**
 * Unit tests for {@link SandboxController}.
 *
 * <p>Strategy: bind a Mockito mock of {@link SandboxService} via Guice so the full Play routing +
 * controller wiring is exercised without any real database or Docker socket.
 *
 * <p>Uses {@link Helpers#route(Application, Http.RequestBuilder)} (Play 3.0 API) to drive requests
 * through the full router. {@code invokeWithContext} was removed in Play 3.0.
 *
 * <p>Sprint 1 required tests (from pr-testing-standards.md): - POST /sandboxes → 303 redirect to
 * /sandboxes/:id - POST /sandboxes/:id/access → redirect to the demo wrapper view on correct PIN -
 * POST /sandboxes/:id/access → 400 on wrong PIN - GET /sandboxes/:id/status → returns HTML fragment
 * (not full page)
 */
public class SandboxControllerTest extends WithApplication {

  private SandboxService sandboxService;

  @Override
  protected Application provideApplication() {
    sandboxService = mock(SandboxService.class);
    return new GuiceApplicationBuilder()
        .overrides(
            new AbstractModule() {
              @Override
              protected void configure() {
                bind(SandboxService.class).toInstance(sandboxService);
              }
            })
        .build();
  }

  // ── POST /sandboxes — create sandbox ──────────────────────────────────────

  @Test
  public void create_withoutAuth_redirectsToLogin() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Burlington, VT",
                    "subdomain", "burlington-vt",
                    "pin", "482917",
                    "adminEmail", "admin@test.com"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).contains("/login");
  }

  @Test
  public void create_redirectsToDashboardListWithFlash() {
    SandboxInstance created = makeSandbox("sb-abc123", SandboxStatus.PROVISIONING);
    when(sandboxService.createSandbox(any(services.CreateSandboxRequest.class)))
        .thenReturn(CompletableFuture.completedFuture(created));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Burlington, VT",
                    "subdomain", "burlington-vt",
                    "pin", "482917",
                    "adminEmail", "admin@test.com"));

    Result result = Helpers.route(app, request);

    // Must be a 303 redirect to the dashboard list (not the detail page)
    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).isPresent();
    assertThat(result.redirectLocation().get()).isEqualTo(routes.SandboxController.index().url());
  }

  @Test
  public void create_flashContainsProvisioningMessage() {
    SandboxInstance created = makeSandbox("sb-xyz999", SandboxStatus.PROVISIONING);
    when(sandboxService.createSandbox(any(services.CreateSandboxRequest.class)))
        .thenReturn(CompletableFuture.completedFuture(created));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Portland, OR",
                    "subdomain", "portland-or",
                    "pin", "123456",
                    "adminEmail", ""));

    Result result = Helpers.route(app, request);

    assertThat(result.flash().get("success")).isPresent();
    assertThat(result.flash().get("success").get()).contains("Demo provisioning initiated");
  }

  @Test
  public void create_blankCityName_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "",
                    "subdomain", "burlington-vt",
                    "pin", "123456",
                    "adminEmail", "admin@test.com"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get()).contains("City name");
  }

  @Test
  public void create_blankSubdomain_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Portland, OR",
                    "subdomain", "",
                    "pin", "123456",
                    "adminEmail", "admin@test.com"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get()).contains("Subdomain");
  }

  @Test
  public void create_invalidSubdomainChars_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Portland, OR",
                    "subdomain", "Portland OR!!!",
                    "pin", "123456",
                    "adminEmail", "admin@test.com"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get()).containsIgnoringCase("subdomain");
  }

  private Result postCreateWithSubdomain(String subdomain) {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Somewhere",
                    "subdomain", subdomain,
                    "pin", "123456",
                    "adminEmail", "admin@test.com"));
    return Helpers.route(app, request);
  }

  @Test
  public void create_reservedSubdomain_redirectsWithReservedError() {
    for (String reserved : ImmutableList.of("architect", "demo", "www", "api")) {
      Result result = postCreateWithSubdomain(reserved);

      assertThat(result.status()).as(reserved).isEqualTo(SEE_OTHER);
      assertThat(result.flash().get("error"))
          .as(reserved)
          .contains("This subdomain is reserved. Choose a different one.");
    }
    verify(sandboxService, never()).createSandbox(any());
  }

  @Test
  public void create_reservedSubdomain_isCaseInsensitive() {
    for (String reserved : ImmutableList.of("Architect", "DEMO", "Www", " aPi ")) {
      Result result = postCreateWithSubdomain(reserved);

      assertThat(result.status()).as(reserved).isEqualTo(SEE_OTHER);
      assertThat(result.flash().get("error"))
          .as(reserved)
          .contains("This subdomain is reserved. Choose a different one.");
    }
    verify(sandboxService, never()).createSandbox(any());
  }

  @Test
  public void create_reservedSubdomain_jsonReturns400WithReservedError() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .header("Accept", "application/json")
            .bodyJson(
                play.libs.Json.newObject()
                    .put("cityName", "Somewhere")
                    .put("subdomain", "architect")
                    .put("pin", "123456")
                    .put("adminEmail", "admin@test.com"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(BAD_REQUEST);
    assertThat(contentAsString(result))
        .contains("This subdomain is reserved. Choose a different one.");
    verify(sandboxService, never()).createSandbox(any());
  }

  @Test
  public void create_subdomainContainingReservedWord_isAccepted() {
    SandboxInstance created = makeSandbox("sb-arch", SandboxStatus.PROVISIONING);
    when(sandboxService.createSandbox(any(services.CreateSandboxRequest.class)))
        .thenReturn(CompletableFuture.completedFuture(created));

    Result result = postCreateWithSubdomain("architect-city");

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isEmpty();
    verify(sandboxService).createSandbox(any());
  }

  @Test
  public void create_invalidPin_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Portland, OR",
                    "subdomain", "portland-or",
                    "pin", "12",
                    "adminEmail", "admin@test.com"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get()).contains("PIN");
  }

  @Test
  public void create_blankPin_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Portland, OR",
                    "subdomain", "portland-or",
                    "pin", "",
                    "adminEmail", "admin@test.com"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get()).contains("PIN");
  }

  // ── POST /sandboxes/:id/access — PIN validation ───────────────────────────

  @Test
  public void validateAccess_correctPin_redirectsToSandboxUrl() {
    SandboxInstance sandbox = makeSandbox("sb-pin1", SandboxStatus.RUNNING);
    when(sandboxService.validatePin("sb-pin1", "482917"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-pin1/access")
            .bodyForm(com.google.common.collect.ImmutableMap.of("pin", "482917"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).isPresent();
    // Now redirects to sandbox URL (no more /view iframe route)
    assertThat(result.redirectLocation().get()).isEqualTo("http://localhost:10001");
  }

  @Test
  public void validateAccess_correctPin_cookieHasSecretTokenValue() {
    SandboxInstance sandbox = makeSandbox("sb-cookie", SandboxStatus.RUNNING);
    when(sandboxService.validatePin("sb-cookie", "482917"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-cookie/access")
            .bodyForm(com.google.common.collect.ImmutableMap.of("pin", "482917"));

    Result result = Helpers.route(app, request);

    // Cookie value must be the sandbox's secret access token, not "granted"
    assertThat(result.cookie("sb_access_sb_cookie")).isPresent();
    assertThat(result.cookie("sb_access_sb_cookie").get().value())
        .isEqualTo("test-secret-token-sb-cookie");
  }

  @Test
  public void validateAccess_correctPin_cookieHasSecureFlags() {
    SandboxInstance sandbox = makeSandbox("sb-flags", SandboxStatus.RUNNING);
    when(sandboxService.validatePin("sb-flags", "482917"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-flags/access")
            .bodyForm(com.google.common.collect.ImmutableMap.of("pin", "482917"));

    Result result = Helpers.route(app, request);

    Http.Cookie cookie = result.cookie("sb_access_sb_flags").get();
    assertThat(cookie.httpOnly()).isTrue();
    assertThat(cookie.secure()).isTrue();
    assertThat(cookie.sameSite())
        .isPresent()
        .hasValue(Http.Cookie.SameSite.LAX);
  }

  @Test
  public void validateAccess_wrongPin_doesNotSetCookie() {
    when(sandboxService.validatePin("sb-pin2", "000000"))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

    SandboxInstance sandbox = makeSandbox("sb-pin2", SandboxStatus.RUNNING);
    when(sandboxService.getSandbox("sb-pin2"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-pin2/access")
            .bodyForm(com.google.common.collect.ImmutableMap.of("pin", "000000"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(BAD_REQUEST);
    assertThat(contentAsString(result)).contains("Incorrect PIN");
    // No cookie on wrong PIN
    assertThat(result.cookie("sb_access_sb_pin2")).isEmpty();
  }

  @Test
  public void validateAccess_tooManyWrongPins_returns429WithoutCheckingPin() {
    SandboxInstance sandbox = makeSandbox("sb-pin4", SandboxStatus.RUNNING);
    when(sandboxService.validatePin(any(), any()))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));
    when(sandboxService.getSandbox("sb-pin4"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    // Default limit is 5 guesses per window.
    for (int i = 0; i < 5; i++) {
      Result wrong =
          Helpers.route(
              app,
              Helpers.fakeRequest()
                  .method("POST")
                  .uri("/sandboxes/sb-pin4/access")
                  .bodyForm(com.google.common.collect.ImmutableMap.of("pin", "00000" + i)));
      assertThat(wrong.status()).isEqualTo(BAD_REQUEST);
    }

    Result limited =
        Helpers.route(
            app,
            Helpers.fakeRequest()
                .method("POST")
                .uri("/sandboxes/sb-pin4/access")
                .bodyForm(com.google.common.collect.ImmutableMap.of("pin", "482917")));

    assertThat(limited.status()).isEqualTo(TOO_MANY_REQUESTS);
    assertThat(limited.header("Retry-After")).isPresent();
    assertThat(contentAsString(limited)).contains("Too many incorrect attempts");
    assertThat(limited.cookie("sb_access_sb_pin4")).isEmpty();
    // The 6th guess was refused before the PIN was looked at.
    verify(sandboxService, times(5)).validatePin(any(), any());
  }

  @Test
  public void validateAccess_correctPinResetsAttemptCount() {
    SandboxInstance sandbox = makeSandbox("sb-pin5", SandboxStatus.RUNNING);
    when(sandboxService.validatePin("sb-pin5", "111111"))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));
    when(sandboxService.validatePin("sb-pin5", "482917"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));
    when(sandboxService.getSandbox("sb-pin5"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    for (int round = 0; round < 3; round++) {
      for (int i = 0; i < 4; i++) {
        Helpers.route(
            app,
            Helpers.fakeRequest()
                .method("POST")
                .uri("/sandboxes/sb-pin5/access")
                .bodyForm(com.google.common.collect.ImmutableMap.of("pin", "111111")));
      }
      Result correct =
          Helpers.route(
              app,
              Helpers.fakeRequest()
                  .method("POST")
                  .uri("/sandboxes/sb-pin5/access")
                  .bodyForm(com.google.common.collect.ImmutableMap.of("pin", "482917")));
      assertThat(correct.status()).isEqualTo(SEE_OTHER);
    }
  }

  @Test
  public void validateAccess_emptyPin_returns400() {
    when(sandboxService.validatePin("sb-pin3", ""))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

    SandboxInstance sandbox = makeSandbox("sb-pin3", SandboxStatus.RUNNING);
    when(sandboxService.getSandbox("sb-pin3"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-pin3/access")
            .bodyForm(com.google.common.collect.ImmutableMap.of("pin", ""));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(BAD_REQUEST);
    assertThat(result.cookie("sb_access_sb_pin3")).isEmpty();
  }

  @Test
  public void pinGate_withValidCookie_bypassesPinFormAndRedirects() {
    SandboxInstance sandbox = makeSandbox("sb-bypass", SandboxStatus.RUNNING);
    when(sandboxService.getSandbox("sb-bypass"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    // Simulate a returning prospect who already has the access cookie
    Http.RequestBuilder request = Helpers.fakeRequest()
        .method("GET")
        .uri("/sandboxes/sb-bypass/access")
        .cookie(play.mvc.Http.Cookie.builder("sb_access_sb_bypass", "test-secret-token-sb-bypass")
            .withHttpOnly(true)
            .withPath("/")
            .build());

    Result result = Helpers.route(app, request);

    // Cookie present → skip form, redirect straight to sandbox URL (no more iframe /view)
    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation().orElse("")).isEqualTo("http://localhost:10001");
  }

  @Test
  public void pinGate_withoutCookie_showsPinForm() {
    SandboxInstance sandbox = makeSandbox("sb-nobypass", SandboxStatus.RUNNING);
    when(sandboxService.getSandbox("sb-nobypass"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    // No cookie — normal flow, show the PIN form
    Http.RequestBuilder request =
        Helpers.fakeRequest().method("GET").uri("/sandboxes/sb-nobypass/access");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    assertThat(contentAsString(result)).containsIgnoringCase("Burlington");
  }

  // ── GET /sandboxes/:id/status — HTMX partial fragment ────────────────────

  @Test
  public void statusFragment_withoutAuth_redirectsToLogin() {
    Http.RequestBuilder request =
        Helpers.fakeRequest().method("GET").uri("/sandboxes/sb-status1/status");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).contains("/login");
  }

  @Test
  public void statusFragment_returnsHtmlFragment_notFullPage() {
    SandboxInstance sandbox = makeSandbox("sb-status1", SandboxStatus.PROVISIONING);
    when(sandboxService.getSandbox("sb-status1"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes/sb-status1/status")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    String body = contentAsString(result);
    // Must be a fragment — no full HTML skeleton
    assertThat(body).doesNotContainIgnoringCase("<!DOCTYPE");
    assertThat(body).doesNotContainIgnoringCase("<html");
    // Must contain the status text
    assertThat(body).containsIgnoringCase("PROVISIONING");
  }

  @Test
  public void statusFragment_provisioningStatus_containsHtmxPollingAttributes() {
    SandboxInstance sandbox = makeSandbox("sb-status2", SandboxStatus.PROVISIONING);
    when(sandboxService.getSandbox("sb-status2"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes/sb-status2/status")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    String body = contentAsString(result);
    // While provisioning: HTMX polling attributes must be present
    assertThat(body).contains("hx-get");
    assertThat(body).contains("hx-trigger");
    assertThat(body).contains("every 3s");
  }

  @Test
  public void statusFragment_runningStatus_containsRedirectScript() {
    SandboxInstance sandbox = makeSandbox("sb-status3", SandboxStatus.RUNNING);
    when(sandboxService.getSandbox("sb-status3"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes/sb-status3/status")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    String body = contentAsString(result);
    // When RUNNING: no HTMX polling (done), but redirect script injected
    assertThat(body).doesNotContain("every 3s");
    assertThat(body).contains("window.location.href");
    assertThat(body).contains("/sandboxes?ready=sb-status3");
  }

  @Test
  public void statusFragment_runningStatus_noHtmxPollingAttributes() {
    SandboxInstance sandbox = makeSandbox("sb-status4", SandboxStatus.RUNNING);
    when(sandboxService.getSandbox("sb-status4"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes/sb-status4/status")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    String body = contentAsString(result);
    // Polling must stop once RUNNING — no hx-trigger
    assertThat(body).doesNotContain("hx-trigger");
  }

  @Test
  public void statusFragment_failedAndDeleteFailedStatus_stopsPollingAndRendersErrorBadge() {
    for (SandboxStatus errorStatus :
        new SandboxStatus[] {SandboxStatus.FAILED, SandboxStatus.DELETE_FAILED}) {
      SandboxInstance sandbox = makeSandbox("sb-err", errorStatus);
      when(sandboxService.getSandbox("sb-err"))
          .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

      Http.RequestBuilder request =
          Helpers.fakeRequest()
              .method("GET")
              .uri("/sandboxes/sb-err/status")
              .session(AuthController.SESSION_KEY, "true");

      Result result = Helpers.route(app, request);

      String body = contentAsString(result);
      assertThat(body).contains("cf-badge-error");
      assertThat(body).contains(errorStatus.name());
      assertThat(body).doesNotContain("hx-trigger");
    }
  }

  @Test
  public void statusFragment_unknownSandbox_returns404() {
    when(sandboxService.getSandbox("nonexistent"))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes/nonexistent/status")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(NOT_FOUND);
  }

  // ── POST /sandboxes/:id/delete & extend ───────────────────────────────────

  @Test
  public void delete_withoutAuth_redirectsToLogin() {
    Http.RequestBuilder request =
        Helpers.fakeRequest().method("POST").uri("/sandboxes/sb-del1/delete");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).contains("/login");
  }

  @Test
  public void extend_withoutAuth_redirectsToLogin() {
    Http.RequestBuilder request =
        Helpers.fakeRequest().method("POST").uri("/sandboxes/sb-ext1/extend");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).contains("/login");
  }

  @Test
  public void extend_existingSandbox_redirectsToDashboardWithFlash() {
    SandboxInstance extended = makeSandbox("sb-ext1", SandboxStatus.PROVISIONING);
    when(sandboxService.extendSandbox("sb-ext1", 30))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(extended)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-ext1/extend")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).isPresent();
    assertThat(result.redirectLocation().get()).isEqualTo(routes.SandboxController.index().url());
    assertThat(result.flash().get("success"))
        .contains("Demo extended and re-provisioning initiated.");
  }

  @Test
  public void extend_missingOrIneligibleSandbox_returns404() {
    when(sandboxService.extendSandbox("sb-missing", 30))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-missing/extend")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(NOT_FOUND);
    assertThat(Helpers.contentAsString(result))
        .contains("Sandbox not found or cannot be extended: sb-missing");
  }

  @Test
  public void reprovision_withoutAuth_redirectsToLogin() {
    Http.RequestBuilder request =
        Helpers.fakeRequest().method("POST").uri("/sandboxes/sb-reprov1/reprovision");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).contains("/login");
  }

  @Test
  public void reprovision_existingSandbox_redirectsToDashboardWithFlash() {
    SandboxInstance reprovisioned = makeSandbox("sb-reprov1", SandboxStatus.PROVISIONING);
    when(sandboxService.reprovisionSandbox("sb-reprov1"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(reprovisioned)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-reprov1/reprovision")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).isPresent();
    assertThat(result.redirectLocation().get()).isEqualTo(routes.SandboxController.index().url());
    assertThat(result.flash().get("success")).isPresent();
    assertThat(result.flash().get("success").get())
        .contains("Re-provisioning initiated for Burlington, VT");
  }

  @Test
  public void reprovision_missingSandbox_returns404() {
    when(sandboxService.reprovisionSandbox("sb-missing"))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-missing/reprovision")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(NOT_FOUND);
  }

  // ── POST /sandboxes/:id/edit — update settings and re-provision ───────────

  @Test
  public void edit_withoutAuth_redirectsToLogin() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-edit1/edit")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Seattle, WA",
                    "googleAnalyticsId", "G-123456",
                    "expirationDate", "2026-12-31",
                    "adminEmail", "admin@seattle.gov",
                    "civiformVersion", "v2.11.0"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).contains("/login");
  }

  @Test
  public void edit_validRequest_updatesAndRedirectsToDashboardWithFlash() {
    SandboxInstance updated =
        makeSandbox("sb-edit1", SandboxStatus.PROVISIONING).toBuilder()
            .cityName("Seattle, WA")
            .googleAnalyticsId("G-123456")
            .expiresAt(Instant.parse("2026-12-31T23:59:59Z"))
            .adminEmail("admin@seattle.gov")
            .civiformVersion("v2.11.0")
            .build();
    when(sandboxService.updateSandbox(eq("sb-edit1"), any(UpdateSandboxRequest.class)))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(updated)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-edit1/edit")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Seattle, WA",
                    "googleAnalyticsId", "G-123456",
                    "expirationDate", "2026-12-31",
                    "adminEmail", "admin@seattle.gov",
                    "civiformVersion", "v2.11.0"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).isPresent();
    assertThat(result.redirectLocation().get()).isEqualTo(routes.SandboxController.index().url());
    assertThat(result.flash().get("success")).isPresent();
    assertThat(result.flash().get("success").get())
        .contains("Settings updated and re-provisioning initiated for Seattle, WA.");

    ArgumentCaptor<UpdateSandboxRequest> captor =
        ArgumentCaptor.forClass(UpdateSandboxRequest.class);
    verify(sandboxService).updateSandbox(eq("sb-edit1"), captor.capture());
    UpdateSandboxRequest captured = captor.getValue();
    assertThat(captured.getCityName()).isEqualTo("Seattle, WA");
    assertThat(captured.getGoogleAnalyticsId()).isEqualTo("G-123456");
    assertThat(captured.getExpiresAt()).isEqualTo(Instant.parse("2026-12-31T23:59:59Z"));
    assertThat(captured.getAdminEmail()).isEqualTo("admin@seattle.gov");
    assertThat(captured.getCiviformVersion()).isEqualTo("v2.11.0");
  }

  @Test
  public void edit_blankCityName_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-edit1/edit")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "",
                    "googleAnalyticsId", "",
                    "expirationDate", "2026-12-31",
                    "adminEmail", "",
                    "civiformVersion", "latest"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get()).contains("City name");
    verify(sandboxService, never()).updateSandbox(any(), any());
  }

  @Test
  public void edit_invalidExpirationDate_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-edit1/edit")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Seattle, WA",
                    "googleAnalyticsId", "",
                    "expirationDate", "not-a-date",
                    "adminEmail", "",
                    "civiformVersion", "latest"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get()).contains("Expiration date");
    verify(sandboxService, never()).updateSandbox(any(), any());
  }

  @Test
  public void edit_invalidAdminEmail_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-edit1/edit")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Seattle, WA",
                    "googleAnalyticsId", "",
                    "expirationDate", "2026-12-31",
                    "adminEmail", "invalid-email",
                    "civiformVersion", "latest"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get())
        .containsIgnoringCase("admin notification email");
    verify(sandboxService, never()).updateSandbox(any(), any());
  }

  @Test
  public void edit_invalidCiviformVersion_redirectsWithErrorFlash() {
    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-edit1/edit")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Seattle, WA",
                    "googleAnalyticsId", "",
                    "expirationDate", "2026-12-31",
                    "adminEmail", "admin@seattle.gov",
                    "civiformVersion", "bad version!"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.flash().get("error")).isPresent();
    assertThat(result.flash().get("error").get()).contains("CiviForm version");
    verify(sandboxService, never()).updateSandbox(any(), any());
  }

  @Test
  public void edit_missingSandbox_returns404() {
    when(sandboxService.updateSandbox(eq("sb-missing"), any(UpdateSandboxRequest.class)))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("POST")
            .uri("/sandboxes/sb-missing/edit")
            .session(AuthController.SESSION_KEY, "true")
            .bodyForm(
                com.google.common.collect.ImmutableMap.of(
                    "cityName", "Seattle, WA",
                    "googleAnalyticsId", "",
                    "expirationDate", "2026-12-31",
                    "adminEmail", "admin@seattle.gov",
                    "civiformVersion", "latest"));

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(NOT_FOUND);
  }

  // ── GET /sandboxes/:id/access — PIN gate page ─────────────────────────────

  @Test
  public void pinGate_existingSandbox_returns200WithPinForm() {
    SandboxInstance sandbox = makeSandbox("sb-gate1", SandboxStatus.RUNNING);
    when(sandboxService.getSandbox("sb-gate1"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(sandbox)));

    Http.RequestBuilder request =
        Helpers.fakeRequest().method("GET").uri("/sandboxes/sb-gate1/access");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    assertThat(contentAsString(result)).containsIgnoringCase("Burlington");
  }

  @Test
  public void pinGate_missingSandbox_returns404() {
    when(sandboxService.getSandbox("gone"))
        .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

    Http.RequestBuilder request = Helpers.fakeRequest().method("GET").uri("/sandboxes/gone/access");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(NOT_FOUND);
  }

  @Test
  public void pinGate_stoppedOrExpiredSandbox_returns404() {
    SandboxInstance stopped = makeSandbox("sb-stopped", SandboxStatus.STOPPED);
    when(sandboxService.getSandbox("sb-stopped"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(stopped)));

    Result stoppedResult =
        Helpers.route(
            app, Helpers.fakeRequest().method("GET").uri("/sandboxes/sb-stopped/access"));
    assertThat(stoppedResult.status()).isEqualTo(NOT_FOUND);

    SandboxInstance expired =
        makeSandbox("sb-exp", SandboxStatus.RUNNING).toBuilder()
            .expiresAt(Instant.now().minus(Duration.ofDays(1)))
            .build();
    when(sandboxService.getSandbox("sb-exp"))
        .thenReturn(CompletableFuture.completedFuture(Optional.of(expired)));

    Result expiredResult =
        Helpers.route(app, Helpers.fakeRequest().method("GET").uri("/sandboxes/sb-exp/access"));
    assertThat(expiredResult.status()).isEqualTo(NOT_FOUND);
  }

  // ── GET /sandboxes — list ─────────────────────────────────────────────────

  @Test
  public void index_withoutAuth_redirectsToLogin() {
    // No portal session → must redirect to /login, not render the dashboard
    Http.RequestBuilder request = Helpers.fakeRequest().method("GET").uri("/sandboxes");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(SEE_OTHER);
    assertThat(result.redirectLocation()).isPresent();
    assertThat(result.redirectLocation().get()).isEqualTo("/login");
  }

  @Test
  public void index_withAuth_returnsHtmlListPage() {
    when(sandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of()));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
  }

  @Test
  public void index_withAuth_jsonRequest_returnsJson() {
    when(sandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of()));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true")
            .header("Accept", "application/json");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    assertThat(result.contentType()).contains("application/json");
  }

  @Test
  public void index_provisioningAndDeletingRows_containHtmxPollingAttributes() {
    SandboxInstance provisioning = makeSandbox("sb-prov1", SandboxStatus.PROVISIONING);
    SandboxInstance deleting = makeSandbox("sb-del1", SandboxStatus.DELETING);
    when(sandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of(provisioning, deleting)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    String body = contentAsString(result);
    assertThat(body).contains("id=\"sandbox-row-sb-prov1\"");
    assertThat(body).contains("hx-select=\"#sandbox-row-sb-prov1\"");
    assertThat(body).contains("id=\"sandbox-row-sb-del1\"");
    assertThat(body).contains("hx-select=\"#sandbox-row-sb-del1\"");
    assertThat(body).contains("hx-trigger=\"every 3s\"");
    assertThat(body).contains("hx-select-oob=\"#sandbox-stats\"");
  }

  @Test
  public void index_runningRow_omitsHtmxPollingAttributes() {
    SandboxInstance running = makeSandbox("sb-run1", SandboxStatus.RUNNING);
    when(sandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of(running)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    String body = contentAsString(result);
    assertThat(body).contains("id=\"sandbox-row-sb-run1\"");
    assertThat(body).doesNotContain("hx-trigger=\"every 3s\"");
  }

  @Test
  public void index_deleteButtons_haveUniqueAriaLabelsPerCivicEntity() {
    SandboxInstance burlington = makeSandbox("sb-run1", SandboxStatus.RUNNING);
    SandboxInstance portland =
        makeSandbox("sb-run2", SandboxStatus.RUNNING).toBuilder().cityName("Portland, OR").build();
    SandboxInstance ofallon =
        makeSandbox("sb-prov1", SandboxStatus.PROVISIONING).toBuilder()
            .cityName("O'Fallon, MO")
            .build();
    SandboxInstance deleted =
        makeSandbox("sb-del1", SandboxStatus.DELETED).toBuilder()
            .cityName("Springfield, IL")
            .build();
    when(sandboxService.listSandboxes())
        .thenReturn(
            CompletableFuture.completedFuture(
                ImmutableList.of(burlington, portland, ofallon, deleted)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    String body = contentAsString(result);
    assertThat(body).contains("aria-label=\"Delete Burlington, VT sandbox\"");
    assertThat(body).contains("aria-label=\"Delete Portland, OR sandbox\"");
    assertThat(body).contains("aria-label=\"Delete O&#39;Fallon, MO sandbox\"");
    assertThat(body).doesNotContain("Delete Springfield, IL sandbox");
  }

  @Test
  public void index_runningRow_rendersOptionsButtonAndEditModal() {
    SandboxInstance running = makeSandbox("sb-run1", SandboxStatus.RUNNING);
    when(sandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of(running)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    String body = contentAsString(result);
    assertThat(body).contains("openOptionsModal(this)");
    assertThat(body).contains("id=\"options-modal\"");
    assertThat(body).contains("id=\"edit-modal\"");
    assertThat(body).contains("id=\"edit-form\"");
    assertThat(body).contains("id=\"edit-past-expiration-warning\"");
    assertThat(body).contains("id=\"edit-civiformVersion-hint\"");
    assertThat(body).contains("aria-describedby=\"edit-civiformVersion-hint\"");
    assertThat(body).contains("https://github.com/civiform/civiform/releases");
    assertThat(body).contains("or use &quot;latest&quot;.");
  }

  @Test
  public void index_withSandboxes_rendersUswdsSortableBorderlessTableMarkup() {
    SandboxInstance running = makeSandbox("sb-run1", SandboxStatus.RUNNING);
    when(sandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of(running)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    String body = contentAsString(result);
    assertThat(body).contains("class=\"usa-table-container--scrollable my-0 rounded-lg\"");
    assertThat(body).doesNotContain("rounded-lg shadow-sm overflow-hidden");
    assertThat(body).contains("tabindex=\"0\"");
    assertThat(body).contains("class=\"usa-table usa-table--borderless w-full\"");
    assertThat(body).doesNotContain("usa-table--borderless w-full text-sm");
    assertThat(body).contains("<caption class=\"usa-sr-only\">Demo sandboxes</caption>");
    assertThat(body).contains(">Days remaining<");
    assertThat(body).containsPattern("<th\\s+scope=\"row\"");
    assertThat(body).contains("class=\"usa-sr-only usa-table__announcement-region\"");
    assertThat(body).contains("aria-live=\"polite\"");
  }

  @Test
  public void index_failedAndDeleteFailedRows_omitHtmxPollingAttributes() {
    SandboxInstance failed = makeSandbox("sb-fail1", SandboxStatus.FAILED);
    SandboxInstance deleteFailed = makeSandbox("sb-delfail1", SandboxStatus.DELETE_FAILED);
    when(sandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of(failed, deleteFailed)));

    Http.RequestBuilder request =
        Helpers.fakeRequest()
            .method("GET")
            .uri("/sandboxes")
            .session(AuthController.SESSION_KEY, "true");

    Result result = Helpers.route(app, request);

    assertThat(result.status()).isEqualTo(OK);
    String body = contentAsString(result);
    assertThat(body).contains("id=\"sandbox-row-sb-fail1\"");
    assertThat(body).contains("id=\"sandbox-row-sb-delfail1\"");
    assertThat(body).doesNotContain("hx-trigger=\"every 3s\"");
  }

  @Test
  public void index_expiredRow_rendersConfiguredAutodeletionGraceDays() {
    // Use a fixed clock so the day count is deterministic regardless of CI
    // server timezone.  Noon UTC on May 1 is still May 1 in
    // America/Los_Angeles, so the LA-based "today" matches the UTC date.
    java.time.Clock fixedClock =
        java.time.Clock.fixed(
            Instant.parse("2030-05-01T12:00:00Z"), java.time.ZoneOffset.UTC);
    SandboxService customSandboxService = mock(SandboxService.class);
    SandboxInstance expiredThreeDaysAgo =
        makeSandbox("sb-exp1", SandboxStatus.RUNNING).toBuilder()
            .expiresAt(Instant.parse("2030-04-28T10:00:00Z"))
            .build();
    when(customSandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of(expiredThreeDaysAgo)));

    Application customApp =
        new GuiceApplicationBuilder()
            .configure("sandbox.autodeletionGraceDays", 14)
            .overrides(
                new AbstractModule() {
                  @Override
                  protected void configure() {
                    bind(SandboxService.class).toInstance(customSandboxService);
                    bind(java.time.Clock.class).toInstance(fixedClock);
                  }
                })
            .build();

    try {
      Helpers.running(
          customApp,
          () -> {
            Http.RequestBuilder request =
                Helpers.fakeRequest()
                    .method("GET")
                    .uri("/sandboxes")
                    .session(AuthController.SESSION_KEY, "true");

            Result result = Helpers.route(customApp, request);

            assertThat(result.status()).isEqualTo(OK);
            String body = contentAsString(result);
            assertThat(body).contains("Autodeletion in 11 days");
            assertThat(body).contains("automatically deleted 14 days after its expiration date");
          });
    } finally {
      Helpers.stop(customApp);
    }
  }

  @Test
  public void index_editWarning_usesDefaultGracePeriod() {
    SandboxInstance running = makeSandbox("sb-run1", SandboxStatus.RUNNING);
    when(sandboxService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of(running)));

    Result result =
        Helpers.route(
            app,
            Helpers.fakeRequest()
                .method("GET")
                .uri("/sandboxes")
                .session(AuthController.SESSION_KEY, "true"));

    assertThat(contentAsString(result))
        .contains("automatically deleted 7 days after its expiration date");
  }

  @Test
  public void index_computesDaysRemainingUsingInjectedClock() {
    java.time.Clock fixedClock =
        java.time.Clock.fixed(
            Instant.parse("2030-05-01T12:00:00Z"), java.time.ZoneOffset.UTC);
    SandboxService mockService = mock(SandboxService.class);
    SandboxInstance sandbox =
        makeSandbox("sb-clock001", SandboxStatus.RUNNING).toBuilder()
            .expiresAt(Instant.parse("2030-05-13T12:00:00Z"))
            .build();
    when(mockService.listSandboxes())
        .thenReturn(CompletableFuture.completedFuture(ImmutableList.of(sandbox)));

    Application clockApp =
        new GuiceApplicationBuilder()
            .configure("durable_jobs.enabled", false)
            .overrides(
                new AbstractModule() {
                  @Override
                  protected void configure() {
                    bind(SandboxService.class).toInstance(mockService);
                    bind(java.time.Clock.class).toInstance(fixedClock);
                  }
                })
            .build();

    try {
      Result result =
          Helpers.route(
              clockApp,
              Helpers.fakeRequest()
                  .method("GET")
                  .uri("/sandboxes")
                  .session(AuthController.SESSION_KEY, "true"));

      assertThat(result.status()).isEqualTo(OK);
      assertThat(contentAsString(result))
          .contains("data-sort-value=\"12\"")
          .contains(">12 days<");
    } finally {
      Helpers.stop(clockApp);
    }
  }

  @Test
  public void negativeAutodeletionGraceDays_failsApplicationStartup() {
    // Mock SandboxService like the rest of this class: the real DockerSandboxService is an eager
    // singleton that connects to Postgres, which would fail first in CI (no database) and mask
    // the config validation this test is about.
    SandboxService mockService = mock(SandboxService.class);
    Application badApp =
        new GuiceApplicationBuilder()
            .configure("sandbox.autodeletionGraceDays", -3)
            .overrides(
                new AbstractModule() {
                  @Override
                  protected void configure() {
                    bind(SandboxService.class).toInstance(mockService);
                  }
                })
            .build();

    org.assertj.core.api.Assertions.assertThatThrownBy(
            // Constructing the controller requires SandboxLifecycleConfig, which validates.
            () -> badApp.injector().instanceOf(SandboxController.class))
        .hasRootCauseInstanceOf(com.typesafe.config.ConfigException.BadValue.class)
        .hasStackTraceContaining("sandbox.autodeletionGraceDays");
  }

  // ── helpers ───────────────────────────────────────────────────────────────

  private SandboxInstance makeSandbox(String id, SandboxStatus status) {
    return SandboxInstance.builder()
        .id(id)
        .cityName("Burlington, VT")
        .civiformVersion("latest")
        .status(status)
        .url("http://localhost:10001")
        .pin("482917")
        .accessToken("test-secret-token-" + id)
        .hostPort(10001)
        .databaseName("sandbox_" + id.replace("-", "_"))
        .adminEmail("admin@test.com")
        .createdAt(Instant.now())
        .expiresAt(Instant.now().plus(Duration.ofDays(30)))
        .build();
  }
}
