package org.openmw

import org.openmw.linux.Paths

/** The paths the companion reads from org.openmw.Constants, set for OpenMW's Linux layout. */
object Constants {
    var USER_FILE_STORAGE = Paths.dsData.absolutePath
    var USER_CONFIG = Paths.openmwConfig.absolutePath
    var USER_OPENMW_CFG = "${Paths.openmwConfig.absolutePath}/openmw.cfg"
    var SETTINGS_FILE = "${Paths.openmwConfig.absolutePath}/settings.cfg"
    var USER_SAVES = "${Paths.openmwData.absolutePath}/saves"
}
