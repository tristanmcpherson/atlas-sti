#!/bin/sh
# SteamOS/Arch launcher script that checks if the current user has permissions to access /dev/ttyACM devices

# zenity dialog without gtk warnings
zen_nospam() {
  zenity 2> >(grep -v 'Gtk' >&2) --title="Atlas Serial Config" --width=300 --height=100 "$@"
}

# execute atlas
atlas() {
  jre/bin/java --enable-preview --add-exports java.base/java.lang=ALL-UNNAMED --add-exports java.desktop/sun.awt=ALL-UNNAMED --add-exports java.desktop/sun.java2d=ALL-UNNAMED -cp "lib/*" com.github.manevolent.atlas.ui.Atlas
}

if [ -n "$RESTART_REQUIRED" ]; then
    zen_nospam --warning --text="A restart is required.]nPlease restart your computer and run the Atlas again."
    exit 1
fi

# launch atlas if user is a member of the uucp group
if groups "$USER" | grep -q "uucp"; then
  atlas
# prompt user to change permissions and 
else
  setup=$(zen_nospam --question --text="User $USER does not have serial device permissions.\nUpdate permissions?")
  
  if [ $? -eq 0 ]; then
    PASS=$(zen_nospam --entry --hide-text --text="Enter your sudo/admin password:")
    # add user to uucp group
    echo "$PASS" | sudo -S usermod -a -G uucp "$USER"
    # confirm user was added the uucp group and prompt for steam deck restart
    if groups "$USER" | grep -q "uucp"; then
      setup=$(zen_nospam --question --text="Steam Deck restart required.\nRestart now?")
      if [ $? -eq 0 ]; then
        echo "$PASS" | sudo -S shutdown -r now
      else
        export RESTART_REQUIRED=1
        zen_nospam --warning --text="Restart aborted.\nRestart required to apply permissions."
      fi
    else
      zen_nospam --warning --text="Failed to set user serial permissions"
    fi
  else
    zen_nospam --warning --text="Canceled permissions change"
  fi
fi
