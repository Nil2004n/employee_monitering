// Demo configuration (generated): the local gateway serves the app and the API from one origin.
export const config = {
  apiUrl: window.location.origin,
  anonKey: "local-demo-publishable-key",
  demoNotice: "Local demo with synthetic data. Nothing here is connected to a live project.",
  features: { screenshots: true },   // the local demo shows synthetic images from the local Storage emulation
};
