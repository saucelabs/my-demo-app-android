package com.saucelabs.mydemoapp.android;

import android.util.Log;

import com.testfairy.FeedbackContent;
import com.testfairy.FeedbackOptions;
import com.testfairy.SessionStateListener;
import com.testfairy.TestFairy;

import java.io.ObjectInputFilter.Config;
import java.util.HashMap;
import java.util.Map;

import backtraceio.library.BacktraceClient;

/**
 * Debug/beta-only Backtrace + Sauce Mobile Beta integration.
 *
 * Backtrace is the sole crash owner. Sauce Mobile Beta is provided by the
 * crashless renamed artifact and supplies beta session/feedback/log behavior.
 *
 * The SDK owns the coexistence contract: it generates a new sauce.correlation_id
 * at every session start, attaches it to that session and hands its managed
 * attributes (sauce.correlation_id, sauce.mobile_beta.session_started,
 * sauce.mobile_beta.session_url, sauce.sdk.coexistence_mode, sauce.release,
 * sauce.dist) into the Backtrace client linked below with TestFairy.setBacktraceClient.
 */
public final class SauceMobileBetaIntegration {

	/** True once beginWithoutCrashHandler ran; the SDK has no context before that and its feedback form would crash. */
	private static boolean started;

	private SauceMobileBetaIntegration() {
	}

	static void initialize(
		MyApplication application,
		final BacktraceClient backtraceClient,
		Map<String, String> sharedAttributes
	) {
		if (BuildConfig.SAUCE_MOBILE_BETA_TOKEN.trim().isEmpty()) {
			Log.w(Config.TAG, "Sauce Mobile Beta is not configured; set SAUCE_MOBILE_BETA_TOKEN (local.properties: sauceMobileBetaToken).");
			return;
		}
		if (BuildConfig.SAUCE_MOBILE_BETA_ENDPOINT.trim().isEmpty()) {
			// The SDK's built-in default server is no longer in service, so a start without an endpoint records nothing.
			Log.w(Config.TAG, "Sauce Mobile Beta is not configured; set SAUCE_MOBILE_BETA_ENDPOINT (local.properties: sauceMobileBetaEndpoint) to the Server Endpoint from Organization Settings > SDK Settings.");
			return;
		}

		final Thread.UncaughtExceptionHandler backtraceCrashHandler =
			Thread.getDefaultUncaughtExceptionHandler();

		if (backtraceClient == null) {
			// Each SDK is configured independently: Mobile Beta still records sessions, there is just no Backtrace report to correlate them with.
			Log.w(Config.TAG, "Backtrace is not configured; Sauce Mobile Beta starts without crash-report correlation.");
		} else {
			// Linked before beginWithoutCrashHandler so the first session's attributes reach Backtrace. At every session start
			// (and on the start response) the SDK writes its managed attributes through BacktraceBase.addAttribute(Map)
			// (backtrace-android 3.7.14+), which updates both the JVM attribute map and the Crashpad annotations, so JVM and
			// native crash reports carry the current session's values. No glue code: the SDK calls Backtrace's public API itself.
			TestFairy.setBacktraceClient(backtraceClient);
		}

		TestFairy.disableAutoUpdate();
		logCallbacks();
		TestFairy.setUserId(MyApplication.getRandomUserId());
		for (Map.Entry<String, String> attribute : sharedAttributes.entrySet()) {
			if (!TestFairy.setAttribute(attribute.getKey(), attribute.getValue())) {
				Log.w(Config.TAG, "Sauce Mobile Beta rejected attribute: " + attribute.getKey());
			}
		}

		// Required before begin: the Server Endpoint from Organization Settings > SDK Settings.
		TestFairy.setServerEndpoint(BuildConfig.SAUCE_MOBILE_BETA_ENDPOINT);

		Map<String, String> options = new HashMap<>();
		options.put("enableCrashReporter", "false");
		TestFairy.beginWithoutCrashHandler(
			application.getApplicationContext(),
			BuildConfig.SAUCE_MOBILE_BETA_TOKEN,
			options
		);
		started = true;
		TestFairy.log(
			"SauceMobileBeta",
			"Started with Backtrace crash ownership. sauce.correlation_id="
				+ TestFairy.getSessionCorrelationId()
		);
		// Also in logcat, so the first session's id is visible without the debug screen.
		Log.i(Config.TAG, "Sauce Mobile Beta session started, sauce.correlation_id: " + TestFairy.getSessionCorrelationId());

		if (Thread.getDefaultUncaughtExceptionHandler() != backtraceCrashHandler) {
			throw new IllegalStateException(
				"Sauce Mobile Beta replaced the default uncaught-exception handler"
			);
		}
	}

	/**
	 * Logs what the SDK reports back, so a run can be followed in logcat (tag SauceLabs):
	 * whether a session started or failed, and whether a feedback from the form was delivered.
	 */
	private static void logCallbacks() {
		TestFairy.addSessionStateListener(new SessionStateListener() {
			@Override
			public void onSessionStarted(String sessionUrl) {
				Log.i(Config.TAG, "Sauce Mobile Beta session started: " + sessionUrl);
			}

			@Override
			public void onSessionFailed() {
				Log.w(Config.TAG, "Sauce Mobile Beta session failed to start");
			}

			@Override
			public void onSessionStopped() {
				Log.i(Config.TAG, "Sauce Mobile Beta session stopped");
			}
		});
		TestFairy.setFeedbackOptions(new FeedbackOptions.Builder().setCallback(new FeedbackOptions.Callback() {
			@Override
			public void onFeedbackSent(FeedbackContent feedbackContent) {
				Log.i(Config.TAG, "Sauce Mobile Beta feedback sent");
			}

			@Override
			public void onFeedbackCancelled() {
				Log.i(Config.TAG, "Sauce Mobile Beta feedback cancelled");
			}

			@Override
			public void onFeedbackFailed(int reason, FeedbackContent feedbackContent) {
				Log.w(Config.TAG, "Sauce Mobile Beta feedback failed (reason=" + reason + ")");
			}
		}).build());
	}

	/**
	 * Tells Sauce Mobile Beta who signed in, during the running session.
	 * Same calls and order as an integration that sets the user at sign-in: an attribute with the account id, then the user id.
	 * Both may be called at any time; nothing else (no stop, no new begin) is needed.
	 */
	public static void onUserSignedIn(String userId) {
		// The login screen accepts any text; only the listed demo accounts are sent, never what a user may have typed.
		if (userId == null || !userId.endsWith("@example.com")) {
			Log.i(Config.TAG, "Sauce Mobile Beta: not a demo account, user not sent");
			return;
		}
		if (!TestFairy.setAttribute("customer_id", userId)) {
			// false also when customer_id already holds this value (a second sign-in): it is recorded then.
			Log.w(Config.TAG, "Sauce Mobile Beta setAttribute(customer_id) returned false: same value as before, or rejected");
		}
		TestFairy.setUserId(userId);
		if (started) {
			Log.i(Config.TAG, "Sauce Mobile Beta user set at sign-in (customer_id and user id), session: " + TestFairy.getSessionUrl());
		}
	}

	/**
	 * Opens the Sauce Mobile Beta feedback form for the running session (the feedback is linked to it).
	 *
	 * @return false, without opening anything, when Sauce Mobile Beta is not configured in this build
	 */
	public static boolean showFeedbackForm() {
		if (!started) {
			return false;
		}
		TestFairy.showFeedbackForm();
		return true;
	}

	/**
	 * Stops the current session and starts a new one. The SDK generates a new
	 * sauce.correlation_id for the new session and pushes it to Backtrace through the sink.
	 */
	public static void restartSession() {
		TestFairy.stop();
		TestFairy.resume();
	}

	/**
	 * @return the SDK-generated correlation id of the current session, or null before the first session start.
	 */
	public static String sessionCorrelationId() {
		return TestFairy.getSessionCorrelationId();
	}
}
