# Clean-clone build (repro-tables-v1), run p16-clean-build-r1

Run status SUCCEEDED; commit 1fe6f30cb6196cb8455b38641e89abaea9cc1c53; sbt check exit 0; 1194.2 s; markTestRun seen: True.

Method: git clone --no-hardlinks of the local repository, checkout --detach, sbt -batch check in the clone (its markers stay inside the clone); same workstation and shared coursier and sbt caches.

One attempt per run ID. Report every attempt (for example '1 of 2 attempts passed').
