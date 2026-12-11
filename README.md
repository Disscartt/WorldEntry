# WorldEntry 1.0.3

Paper plugin for the server's `world` survival world.

## Features
- First `/survivaljoin <player>` entry: chooses a random safe surface location inside the world's existing border.
- Later entries: returns the player to their saved last location in `world`.
- Saves player locations periodically, on logout, and when they teleport out of the survival world.
- Does not create, resize, or move the world border.

## Build
Requires JDK 25 and Maven 3.9+:

```bash
mvn clean package
```

The JAR is created at `target/WorldEntry-1.0.3.jar`.

## GitHub Actions build
Push this project to a GitHub repository on the `main` branch, or run the `Build WorldEntry` workflow manually from the Actions tab. Download the `WorldEntry-1.0.3` artifact from the completed workflow run.

## Install
Put the JAR in the server's `plugins` folder and restart the server. Keep `plugins/WorldEntry/locations.yml` when updating to preserve saved player locations.

The portal must invoke `/survivaljoin <player>` through its command action. Verify the Multiverse-Portals command-action syntax for the installed version before changing the portal configuration.
