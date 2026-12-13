// OpenMW-DS for Linux: fallbacks for companion hooks that OpenMW's shared `components`
// library calls but only the game itself defines (in androidmain.cpp).
//
// The launcher, wizard and other tools link `components` too. Without these weak, do-nothing
// definitions they would fail to link; in the game, androidmain.cpp's real definitions win.
// If a future OpenMW-DS patch calls another androidmain.cpp function from `components`,
// the launcher's link fails with "undefined reference to X": add a weak X here.

__attribute__((weak)) void drainCompanionCommands() {}
