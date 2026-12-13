package org.peekaboot.petclinic;

record DeclaredDependency(String key, String version, String scope, boolean optional) {

	String describe() {
		return "(" + version + ", " + scope + (optional ? ", optional" : "") + ")";
	}

}
