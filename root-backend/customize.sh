#!/system/bin/sh
SKIPMOUNT=true
ui_print "Installing Cinderbox root profile commands only"
set_perm "$MODPATH/bin" 0 0 0755
set_perm "$MODPATH/bin/cbroot04" 0 0 0755
set_perm "$MODPATH/native-catalog.tsv" 0 0 0644
ui_print "No game files or permissions were changed. Enable/use from Companion."
