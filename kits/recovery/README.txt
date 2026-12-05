Evergreen recovery stick
========================

For a head unit that won't finish starting after an Evergreen install or update.
It uninstalls Evergreen, which puts every file Evergreen changed back to stock,
then restarts the head unit.

Needs NEMESIS 1.17.2 or later for a unit whose screen doesn't come up: from that
version NEMESIS reads a USB stick by itself when Android doesn't start.

1. Copy these files to the top of an empty USB stick (FAT32 or exFAT):
   NEMESIS.data, NEMESIS.sh, NEMESIS.emergency
2. Plug it in and start the car. Leave it in for about two minutes.
3. The head unit restarts once Evergreen is removed. Take the stick out then,
   so it doesn't run again on a later start.

If the screen works, NEMESIS asks before running it: Yes uninstalls Evergreen.
If Evergreen isn't installed, nothing happens.

The stick keeps a log, evergreen-recovery.log. If the uninstall didn't finish,
open an issue at https://github.com/zpoon/gen5w-Evergreen/issues with that log.
