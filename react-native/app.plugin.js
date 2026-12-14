const { withGradleProperties, withInfoPlist } = require('expo/config-plugins');

/**
 * Expo makes android/ and ios/ anew, so it writes there what other apps write by hand (README.md): the provider's ID, where a social
 * login comes back to on Android, and the two texts iOS asks for, unless app.json has its own (`ios.infoPlist`).
 */
module.exports = (config, { providerId } = {}) => {
  if (!providerId) throw new Error('@webfon/react-native: give the plugin your providerId, in app.json');
  config = withGradleProperties(config, (c) => {
    c.modResults = c.modResults.filter((line) => line.key !== 'webfonProviderId');
    c.modResults.push({ type: 'property', key: 'webfonProviderId', value: providerId });
    return c;
  });
  return withInfoPlist(config, (c) => {
    c.modResults.NSMicrophoneUsageDescription ??= 'Lets you talk to our team on a call.';
    c.modResults.NSCameraUsageDescription ??= 'Lets you show your camera on a video call and send photos and videos in the chat.';
    return c;
  });
};
