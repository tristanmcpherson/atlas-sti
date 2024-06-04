package com.github.manevolent.atlas.logic;

import java.io.IOException;

public interface TableComparer {

    float compare(TableExecution a, TableExecution b) throws IOException;

}
