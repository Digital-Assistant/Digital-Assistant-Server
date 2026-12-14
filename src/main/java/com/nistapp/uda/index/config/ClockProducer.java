package com.nistapp.uda.index.config;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

import java.time.Clock;

/** The server clock as a bean, so that a test can give a dated rule its own clock. */
@ApplicationScoped
public class ClockProducer {

	@Produces
	@Singleton
	Clock utcClock() {
		return Clock.systemUTC();
	}
}
