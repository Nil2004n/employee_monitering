// Runtime configuration. In production replace both values (apiUrl = the project URL, anonKey = the PUBLISHABLE key).
// A service-role key must never appear here or anywhere in the browser.
// The local demo gateway serves this directory and the API from the same origin, so no key is needed there.
export const config = {
  apiUrl: window.location.origin,
  anonKey: "local-demo-publishable-key",
  demoNotice: "Local demo with synthetic data. Nothing here is connected to a live project.",
};
