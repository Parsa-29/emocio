#!/bin/zsh
# A local copy only. Never pass selected paths as AppleScript or shell source.
set -eu
cd "${0:A:h}"
export PATH="/opt/homebrew/bin:/usr/local/bin:/Library/Frameworks/Python.framework/Versions/Current/bin:/usr/bin:/bin"
source_folder=$(/usr/bin/osascript -e 'POSIX path of (choose folder with prompt "Choose one reviewed project to copy")') || exit 0
destination=$(/usr/bin/osascript -e 'POSIX path of (choose folder with prompt "Choose a private location outside the project for the new copy")') || exit 0
copy="${destination}Emocio-$(/bin/date +%Y%m%d-%H%M%S)"
./emocio workspace "$source_folder" "$copy" --review > /dev/null
if [[ -d "$copy" ]]; then
  print 'Copy ready. In the paired browser, select Dashboard → Move from Mac and choose the new Emocio folder.'
else
  print 'Cancelled. No files copied.'
fi
