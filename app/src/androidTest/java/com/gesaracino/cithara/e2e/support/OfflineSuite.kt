package com.gesaracino.cithara.e2e.support

/**
 * Tags the end-to-end cases of the offline subset (OUX-4.04): the cases that cover what the app does with the server away,
 * with the network gone or with the connection cut, and what it sends afterwards. The weekly workflow
 * `.github/workflows/offline-suite.yml` runs exactly these through the instrumentation argument `annotation`
 * (`tools/api-compat/run-e2e.sh <server> <serial> --annotation com.gesaracino.cithara.e2e.support.OfflineSuite`).
 *
 * On a class it tags every case of the class; on a function, that case. A case that needs the host harness (the opt-in
 * host-assisted playlist cases of E2E014Test) is not part of the subset. Add the tag to a new case that belongs here, and
 * keep the list of tagged cases in `tools/api-compat/README.md` ("The offline subset") current.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class OfflineSuite
