package sample

import org.junit.platform.suite.api.IncludeClassNamePatterns
import org.junit.platform.suite.api.SelectClasses
import org.junit.platform.suite.api.Suite

@Suite
@SelectClasses([ParallelASpec, ParallelBSpec])
@IncludeClassNamePatterns('.*')
class ParallelSpecSuite {
}
