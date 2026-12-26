package sample;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/** Runs two test classes, of which a test runs only the first one on its own as well. */
@Suite
@SelectClasses({SecondTest.class, ClassTemplateTest.class})
class MemberSuite {
}
