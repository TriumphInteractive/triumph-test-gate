package sample

import org.junit.platform.suite.api.IncludeClassNamePatterns
import org.junit.platform.suite.api.SelectClasses
import org.junit.platform.suite.api.Suite

/** Runs two specifications and a class of Jupiter. */
@Suite
@SelectClasses([FirstSpec, StepSpec, SecondTest])
@IncludeClassNamePatterns('.*')
class SpecSuite {
}
