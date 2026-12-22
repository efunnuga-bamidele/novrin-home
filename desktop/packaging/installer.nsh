; Removing the app also removes what it wrote for itself: starting with Windows, and opening novrinhome: links.
!macro customUnInstall
  ${ifNot} ${isUpdated}
    DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "Novrin Home"
    DeleteRegKey HKCU "Software\Classes\novrinhome"
  ${endIf}
!macroend
