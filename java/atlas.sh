#!/bin/sh

# zenity dialog without gtk warnings
zen_nospam() {
  zenity 2> >(grep -v 'Gtk' >&2) --title="Atlas Serial Config" --width=300 --height=100 "$@"
}

# execute atlas
atlas() {
  jre/bin/java --enable-preview --add-exports java.base/java.lang=ALL-UNNAMED --add-exports java.desktop/sun.awt=ALL-UNNAMED --add-exports java.desktop/sun.java2d=ALL-UNNAMED -cp "lib/*" com.github.manevolent.atlas.ui.Atlas
}

# launch atlas if user is a member of the dialout group
if groups "$USER" | grep -q "dialout"; then
  atlas
# prompt user to change permissions and 
else
  setup=$(zen_nospam --question --text="User $USER does not have serial device permissions.\nUpdate permissions?")
  
  if [ $? -eq 0 ]; then
    sudo_pasword=$(zen_nospam --entry --hide-text --text="Enter your sudo/admin password:")
    # add user to dialout group
    echo "$sudo_password" | sudo -S usermod -a -G dialout "$USER"
    # confirm user was added the dialout group and launch atlas
    if groups "$USER" | grep -q "dialout"; then
      atlas
    else
      zen_nospam --warning --text="Failed to set user serial permissions"
    fi
  else
    zen_nospam --warning --text="Canceled permissions change"
  fi
fi


