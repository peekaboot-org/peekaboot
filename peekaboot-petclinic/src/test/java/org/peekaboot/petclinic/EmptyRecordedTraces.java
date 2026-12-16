package org.peekaboot.petclinic;

import org.peekaboot.backend.tracing.RecordedTraces;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.digest.ErrorDigest;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;

/** For tests that wire the reset without Peekaboot's own beans. */
final class EmptyRecordedTraces {

	private EmptyRecordedTraces() {
	}

	static RecordedTraces create() {
		return new RecordedTraces(new InMemoryTraceStore(new PeekabootTracingProperties()), new ErrorDigest(), false);
	}

}
