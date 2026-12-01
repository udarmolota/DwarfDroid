# DwarfDroid

Work in progress: an unofficial Android launcher for Dwarf Fortress. It runs the game's own
Linux x86_64 build (the Steam version) on ARM64 phones under box64.

DwarfDroid ships no game files and distributes none: you bring your own copy. It is not developed
by or affiliated with Bay 12 Games or Kitfox Games.

## State

Early. On the one phone it has been tried on (Galaxy S25 Ultra) the game starts, draws, takes
touch and keyboard input, plays sound and exits back to the launcher. An instance is made either
by downloading the game from the player's own Steam account (the Game tab of the bottom bar:
app 975370, depots 975371 for the shared data and 975373 for the Linux binaries, newest public
build) or from a zip of the game folder.

The launcher itself is still [PriDroid](https://github.com/udarmolota/pridroid) 0.1.5 under a new
name: most screens, texts and settings were written for Prison Architect and have not been
adapted yet. The launch path is Dwarf Fortress's own. The on-screen controls and their editor
(left menu) come from OxyDroid; the bundled layout is a first, provisional one for Dwarf Fortress.

## Getting the game without signing in to Steam here

The Game tab downloads the game with your Steam account and also leaves a zip copy of it in
`Download/DwarfDroid`. If you would rather not enter your Steam account in the launcher, download
the Linux version on a PC with [DepotDownloader](https://github.com/SteamRE/DepotDownloader):

```
DepotDownloader -app 975370 -depot 975371 -depot 975373 -username YOURUSERNAME -password YOURPASSWORD
```

(975371 is the game data, 975373 the Linux program.) Zip the folder it makes, copy the zip to the
phone and pick it in "Add game instance". A Linux Steam folder
(`~/.steam/steam/steamapps/common/Dwarf Fortress`) can be zipped the same way. The Windows version
does not run; the installer says so.

The launcher adds the x86_64 SDL2, SDL2_image and libpng12 it needs and removes files the game
does not use on the phone.

## How it runs the game

Dwarf Fortress's executable is linked at a fixed address that collides with the Java heap of an
Android app process, so the game runs as a separate process (`libdwarfdroid_exec.so`):

- box64 translates the game's x86_64 code;
- the game draws with SDL's software renderer; box64 hands each finished frame to the app through
  shared memory, and the app shows it;
- touch, on-screen buttons and keys go the other way, as SDL events in the same shared memory;
- the game's FMOD outputs through a small ALSA shim on top of AAudio.

The game needs three x86_64 libraries that its Steam depots do not ship: SDL2, SDL2_image and
libpng12. The launcher carries them (`app/src/main/assets/df_x64/`) and copies them into the game
folder after a Steam download or a zip install, unless the folder already has them.

## Building

Android Studio or `gradlew :app:assembleDebug`, NDK 27.0.12077973. `box64/` is a git submodule:
the launcher's own box64 fork.

## Licence

GPL-3.0, see `LICENSE` and `NOTICE`. `NOTICE` is still PriDroid's, with the project name
replaced.
