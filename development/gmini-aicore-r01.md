# G-mini Dot R01: AICore provider candidate

This is a text-only experimental adapter, not a released autonomous agent.
It uses Android ML Kit direct model access (genai-prompt 1.0.0-beta4),
selecting PREVIEW + FULL explicitly. The selected configuration does not
guarantee a particular Gemini Nano version on every device. Verify the
actual model and status on the target Pixel before acceptance.

## Scope and contract

- The existing LlmProvider and ProviderConfig.resolveRequest boundaries are
  reused. No parallel generation lifecycle, database, scheduler or tool executor.
- Only a downloaded AVAILABLE model is advertised. No automatic model download,
  account credential, cloud fallback or remote request is initiated by this adapter.
- Input is counted using the SDK. The sum of input and output must fit the
  smaller of the device token limit, caller budget and 4096-token R01 cap.
  Ordinary Agora generation uses a 256-token output reservation for this preview; direct adapter callers may request a different valid output limit. The input history budget reserves this output before projection, and actual SDK token count is still checked.
- One AICore request at a time. Resources are released on completion and
  cancellation is propagated. Only a natural terminal stop with nonblank
  text is published as success; truncated or unknown terminal responses fail.
- Tools, tool history, hosted execution and images are explicitly unsupported.
  Native multi-turn text roles and system instruction are forwarded. Temperature,
  output length and thinking on/off are forwarded. Other controls are not
  qualified; a complete field audit and capability gating remain required.
- AICore background use and quota restrictions are respected; no workaround.
  Actual background execution requires a separately configured supported backend.

## Acceptance status

- [x] Implement initial LlmProvider adapter.
- [x] Add unit test cases for token budget and terminal semantics.
- [ ] Compile both app flavors; resolve dependency/license compatibility and
  verify no change in existing provider behavior.
- [ ] Run tests: `./gradlew :app:testFdroidDebugUnitTest --tests '*AICoreProviderTest'`.
- [ ] Verify actual model identity, status, token limit and local text generation
  on Pixel 9 with the developer preview enabled.
- [x] Register the provider with credential-free configuration and reserve its name.
- [x] Validate thinking and system instruction availability before generating.
- [x] Add explicit model discovery in Settings and shared request admission limits.
- [x] Avoid sending unsupported tool schemas and prevent external image transcription for Nano turns.
- [ ] Qualify provider/model discovery and settings with the existing registry,
  model capabilities and tool admission. Do not classify AICore as a remote
  provider requiring an API key or a URL. No user-visible selection in this slice.
- [ ] Implement separately reviewed tool bridge and compact autonomous cycles
  through the existing Loops and Tasks. No automatic shell permissions.
- [ ] Build an ARM64 APK and run the offline device smoke test.

No Android build or Pixel inference has been verified in this change.
The draft must not be merged as a finished R01.

References:
- https://developers.google.com/ml-kit/genai/prompt/android/get-started
- https://developers.google.com/ml-kit/genai/prompt/android/select-model
- https://developers.google.com/android/reference/kotlin/com/google/mlkit/genai/prompt/GenerativeModel

## Build status
GitHub Actions has returned no workflow runs for the R01 branch; the APK remains unbuilt. The source changes are not runtime acceptance evidence. The preview build is opt-in with `./gradlew assembleFdroidRelease -PgminiPreview=true` after the standard native dependency preparation.
