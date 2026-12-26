package sample;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

@Suite
@SelectClasses(QuietLaunchTest.class)
class QuietLaunchSuite {
}
