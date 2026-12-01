# LobbyAuth
Paper 26.3 / Java 25 plugin: /lobby, /back, /register, /login with a built-in SQLite database.

Build: `mvn package` -> `target/LobbyAuth.jar` (or push to GitHub and download the jar from the Actions tab).
Install: put the jar in `plugins/`, start the server, edit `plugins/LobbyAuth/config.yml`, then `/lobbyauth reload`.
Remove AuthMe before using this so the two don't fight.
