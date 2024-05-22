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

# zenity dialogs for adding user to uucp group
change() {
  setup=$(zen_nospam --question --text="User: $USER does not have serial device permissions.\nUpdate permissions?")
  if [ $? -eq 0 ]; then
    # prompt user for sudo password
    PASS=$(zen_nospam --entry --hide-text --text="Enter your sudo/admin password:")
    if [ $? -eq 0 ]; then
      # add user to group
      echo "$PASS" | sudo -S usermod -a -G uucp "$USER"
      # create temp file indicating restart needed
      touch /tmp/restartrequired.status
      if groups "$USER" | grep -q "uucp"; then
        setup=$(zen_nospam --question --text="Permissions applied successfully.\nSteam Deck restart required.\nRestart now?")
        if [ $? -eq 0 ]; then
          # restart steam deck
          echo "$PASS" | sudo -S shutdown -r now
        else
          zen_nospam --warning --text="Restart aborted.\nRestart required to apply permissions."
        fi
      else
        zen_nospam --warning --text="Failed to set user serial permissions."
      fi
    else
      zen_nospam --warning --text="Canceled."
    fi
  else
    zen_nospam --warning --text="Canceled permissions change."
  fi
}

if groups "$USER" | grep -q "uucp"; then
  if [ -f "/tmp/restartrequired.status" ]; then
    # prompt for restart
    zen_nospam --warning --text="A restart is required.\nRestart and try again."
  else
    # launch atlas
    atlas
  fi
else
  # start change permission function
  change
fi
