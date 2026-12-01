# DwarfDroid

Work in progress: an unofficial Android launcher for Dwarf Fortress. It runs the game's own
Linux x86_64 build (the Steam version) on ARM64 phones under box64.

DwarfDroid ships no game files and distributes none: you bring your own copy. It is not developed
by or affiliated with Bay 12 Games or Kitfox Games.

## State

Alpha (0.1.0). Tested on one phone (Galaxy S25 Ultra, Snapdragon 8 Elite): the game installs,
starts, draws, takes touch and keyboard input, plays sound, saves and exits back to the launcher.
An instance is made either by downloading the game from the player's own Steam account (the Game
tab: app 975370, depots 975371 for the shared data and 975373 for the Linux binaries, newest
public build) or from a zip of the game folder.

What there is:

- on-screen controls with an editor (left menu); pinch to zoom, two fingers to move the map;
- the Workshop tab (Dwarf Fortress mods without signing in) and a Mods screen (on / off, install
  a ZIP, delete);
- import and export of saves and game settings;
- per-game settings: interface size, frame rate limit, simulation limit; the game is frozen while
  the launcher is in the background;
- Dwarf Fortress news from Steam on the main screen.

Not yet: DFHack (mods that need it do not work); the Windows version of the game does not run.

The launcher grew out of [PriDroid](https://github.com/udarmolota/pridroid) 0.1.5; the controls
and their editor come from OxyDroid, the Mods screen from Syxdroid.

## Getting the game without signing in to Steam here

The Game tab downloads the game with your Steam account and also leaves a zip copy of it in
`Download/DwarfDroid`. If you would rather not enter your Steam account in the launcher, your own
Steam on a PC can download the Linux version:

1. With Steam running, open `steam://open/console` in a browser.
2. Run `download_depot 975370 975371` (the game data, about 1.4 GB) and wait for
   "Depot download complete"; then run `download_depot 975370 975373` (the Linux program).
3. Put the files of both folders, `Steam\steamapps\content\app_975370\depot_975371` and
   `depot_975373`, together in one folder and zip it.
4. Copy the zip to the phone and add it with "Add game instance".

A Linux Steam folder (`~/.steam/steam/steamapps/common/Dwarf Fortress`) can be zipped the same
way. The Windows version does not run; the installer says so. The in-app wiki has the same steps
in four languages.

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

GPL-3.0, see `LICENSE` and `NOTICE`.
