# Name and logo

The code of Quervia is free software under the GNU Affero General Public License 3.0 (see [LICENSE](LICENSE)). The
licence covers the code, not the name "Quervia" or its logo. They identify the app, website and service run by the
Quervia project at quervia.de, so people know which one they are using.

You may:

- use the name to refer to the project, for example "based on Quervia" or "a fork of Quervia";
- build and run the code unchanged for yourself, for testing, or to contribute back.

If you publish a modified app or run your own public instance, please:

- give it your own name and logo, and do not suggest that the Quervia project runs or endorses it;
- use your own application id instead of `de.quervia.app` (`applicationId` in `app/build.gradle.kts`) and your own
  signing key;
- use your own domain for app links instead of quervia.de (`AndroidManifest.xml`, `web/public/.well-known/`);
- point the app at your own server (`-PopenMapsEndpoint=…` when building) instead of `api.quervia.de`, and name
  yourself as the operator in `web/operator.json`.

The Quervia service at `api.quervia.de` is run for the Quervia app and website. Other apps and forks should run their
own backend (see `backend/`); it is built for exactly that.

Questions about the name or logo: open an issue.
