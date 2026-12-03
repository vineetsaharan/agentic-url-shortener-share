// Used only by `npm run test:ci`. GitHub's Linux runners block Chrome's sandbox for unprivileged users, so CI uses a
// launcher that turns it off. The tests only ever load the app's own pages; nothing untrusted is browsed.
module.exports = function (config) {
  config.set({
    frameworks: ['jasmine'],
    plugins: [require('karma-jasmine'), require('karma-chrome-launcher')],
    customLaunchers: {
      ChromeHeadlessCI: {
        base: 'ChromeHeadless',
        flags: ['--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage'],
      },
    },
  });
};
