// OpenMW-DS for Linux: definitions androidmain.cpp expects from Android-only patches that the
// Linux build leaves out (linux/android-only-patches.txt). Built into the game only.

#include <osg/ref_ptr>
#include <osgViewer/Viewer>

// On Android, base-changes.patch defines this and engine.cpp fills it in, for androidmain.cpp's
// surface lost/regained handlers. Those handlers never run on Linux and return early while it
// is empty, so an empty one is all androidmain.cpp needs.
osg::ref_ptr<osgViewer::Viewer> g_viewer;
