package com.hdb.simulator;

import java.net.URI;

@FunctionalInterface
interface CallbackTransport {
    int post(URI target, String json) throws Exception;
}
