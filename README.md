# L2Hub

**English** · [Русский](README.ru.md)

**L2Hub is your own Lineage II server on your PC, one button away.** Pick a chronicle, click “Install”, then “Play”: L2Hub downloads the server, builds it, sets up the database and launches your game client. Play alone in a living world or with friends.

![L2Hub: the High Five chronicle](docs/screenshots/chronicle_en.jpg)

> **Disclaimer.** L2Hub is a fan-made tool for local play. It is not affiliated with NCSoft, contains and distributes no game clients or NCSoft files, runs no public servers and sells nothing. Lineage II and the chronicle names are trademarks of NCSoft Corporation.

## What's inside

- **Chronicles in one click.** Interlude, Gracia Epilogue, High Five, Classic (Tales Untold), Essence (Samurai Crow) run on [L2J Mobius](https://gitlab.com/MobiusDevelopment/L2J_Mobius) with our mods; C4 runs on [L2Solo](https://github.com/pmbstyle/L2Solo) with its 1,700 bots. About thirty more Mobius chronicles install as is, without mods. You can also connect your own server build (L2J on Java, or a bundle with its own database).
- **A living world for one.** Phantom hunters grow along with you: they level on spots, form parties, trade in Giran, raid bosses, join PvP events, the Olympiad and the Seven Signs, and challenge you to duels. They have dreams, quarrels, const parties and a memory of the world’s past. On High Five a pawn friend waits for you instead of outleveling you, a hunter can be hired for adena, a companion can be sent shopping, and your own second character can join the party. Much of this is turned on in “Server settings”. Companions join your party (`.buddy`). You can actually talk to the bots: their “brains” run on an LLM if you plug in your own key (DeepSeek or any OpenAI-compatible API) or your own model (LM Studio, Ollama).
- **Solo-friendly mods.** A buffer and a GM shop next to gatekeepers, champions and rare super champions, daily tasks (`.daily`), seasonal events all year round, “World now” (`.world`) and the Alt+B board. The Olympiad, the Seven Signs and the epic bosses are tuned for a small world: one player plus the hunters is enough. Every mod can be switched off.
- **Server modes.** “Hardcore” (x1, like retail, no conveniences), “x10” (experience x15 → x1 by level, expensive top gear in the GM shop), “PvP-craft”, “PvP”, or “Customize” with every server config and its description.

  ![Server settings](docs/screenshots/server_settings_en.jpg)

- **“My World”.** Where every hunter is and what they're doing, raid and epic bosses, the Olympiad, super champions, upcoming events and the world annals — without logging into the game.

  ![My World](docs/screenshots/my_world_en.jpg)

- **With friends.** Radmin VPN, Tailscale, ZeroTier or a LAN: L2Hub sets the addresses and packs a client or an `L2.ini` for your friend.
- **Database backups** before every start and a two-click rollback. **“Check everything”** tells you what broke and how to fix it.
- **Twelve window themes** (“L2Hub” → “Appearance”): from the default gold to retro ones in the spirit of old Windows.

  ![Window themes](docs/screenshots/themes.jpg)

- **Russian and English interface** (“L2Hub” → “Interface language”). The in-game texts of our mods follow it too: announcements, the `.world`, `.buddy`, `.hunters`, `.daily` and `.raid` windows and the Alt+B board. In an English world the pawns speak English and carry English names: “Server settings” → “Population” → “Pawn names”; your own pack of names and personalities is a single file (`docs/POPULATION.md`, in Russian).

## Requirements

- Windows 10 or 11 (64-bit), 16 GB of RAM or more, 5–10 GB of disk per chronicle.
- **Bring your own game client.** L2Hub neither distributes clients nor links to them. You need a client of the same chronicle and build as the server (the protocol is shown on the chronicle card). For Classic and Essence the official 4game client of the right build works: L2Hub starts it with a separate ini pointing to your PC and changes nothing in the client. Interlude, Epilogue and High Five need a client system for private servers. C4 needs the L2Solo client (a link to their download is in the install window).
- Java, MariaDB, server sources and geodata are downloaded by L2Hub itself, from official sources, with checksum verification. The window needs the Microsoft Edge WebView2 Runtime: Windows 11 always has it, on Windows 10 the installer will tell you.

## Installation

1. Download `L2Hub-<version>-setup.exe` from the [releases page](https://github.com/kraffty4/L2Hub/releases). The program is not signed, so Windows may show “Windows protected your PC”: click “More info” → “Run anyway”. File checksums are in the release's `SHA256SUMS.txt`.
2. The installer sets L2Hub up for the current user, without admin rights, and asks for a data folder: Latin letters only, no spaces, e.g. `C:\L2Hub`. Servers, databases and backups go there, 5 GB and more. There is also a portable zip that keeps its data next to the program.
3. Open L2Hub, pick a chronicle and click “Install”. The server takes a few minutes to build.
4. Point L2Hub to your client folder with the link in the chronicle header: it searches your drives for clients.
5. “Play”. Use any new username and password: the account is created on first login.

L2Hub checks for updates by itself and installs them with one click. The portable zip is updated by hand: stop the server, close L2Hub and extract the new archive where the L2Hub folder is, replacing files — servers, the database and settings in its `home` subfolder stay. Bugs and ideas go to [Issues](https://github.com/kraffty4/L2Hub/issues) or to the “Feedback” button in the window. Missing a chronicle? Click “I want this chronicle” on its card: the one with the most votes gets finished first.

## If something goes wrong

Start with “Check everything”: it names what is broken and suggests how to fix it.

**Database port 3306 is taken by another program.** L2Hub keeps its worlds in its own MariaDB on port 3306. If another database already holds that port (MySQL, XAMPP, OpenServer, MariaDB from another folder, a Windows service left by an earlier L2J server install), L2Hub starts neither its database nor the server and tells you which program holds the port. Stop that database or its service (`services.msc`) and start the server again. Before version 1.3.9, L2Hub silently started the server on that other database in this case. If your world already lived there, move it: while that database is running, create a backup (“Service” → “Database backups” → “Create backup”), then stop it and restore this backup with “Roll back”. L2Hub will start its own MariaDB and load the world into it, creating this chronicle's database there if it does not exist yet. While that other database is running, the chronicle's “Overview” shows “The database port is taken by another database” and names the program, and roll back, wipe, database reinstall and granting GM permissions will not start, so nothing gets written to it.

## What L2Hub doesn't do

- It doesn't distribute clients, private-server client systems or any other NCSoft files.
- It doesn't run public servers and doesn't sell anything.
- It doesn't touch your client without asking: settings and the Russian language for 4game clients live in separate copies of the files.

## From source

Python 3.12 and [uv](https://docs.astral.sh/uv/): `cd launcher`, `uv sync`, `uv run python -m l2hub`. Project layout and rules (in Russian): [AGENTS.md](AGENTS.md); the plan: [docs/PLAN.md](docs/PLAN.md); building the exe and the installer: [docs/RELEASE.md](docs/RELEASE.md).

## Authors

L2Hub is made together, as equals:

- [Kraffty](https://github.com/kraffty4)
- [selaquik](https://github.com/selaquik)
- [Лев Кейвилл](https://github.com/levkeyvill)
- [apophuy](https://github.com/Apophuy)
- [aegames1](https://github.com/aegames1)

## Licenses and thanks

L2Hub uses two licenses ([LICENSE](LICENSE)). The patches to L2J Mobius and the phantoms module (`patches/`, `phantoms/`) are [GPL-3.0](LICENSES/GPL-3.0.txt): part of Mobius is GPL, so they are too. Everything else — the launcher, tools and docs — is under [PolyForm Noncommercial 1.0.0](LICENSES/PolyForm-Noncommercial-1.0.0.md): you may use, change and share it for any noncommercial purpose, keeping the link to this project; commercial use, including a server for other people with donations or paid services, is not allowed. Versions up to 0.5.238 were released entirely under GPL-3.0. The L2Hub name and logo are not for promoting other servers. Third-party components and their licenses are listed in [THIRD_PARTY.md](THIRD_PARTY.md). Thanks to [L2J Mobius](https://gitlab.com/MobiusDevelopment/L2J_Mobius), [L2Solo](https://github.com/pmbstyle/L2Solo), L2J Geodata, [l2mapconv](https://github.com/m49n/l2mapconv-public) and [l2-world-map](https://github.com/npetrovski/l2-world-map).

If L2Hub is useful to you and you'd like to say thanks: [Buy Me a Coffee](https://buymeacoffee.com/kraffty) or [Boosty](https://boosty.to/kraffty4). It's voluntary and only for the launcher itself: a donation gives nothing in the game.
