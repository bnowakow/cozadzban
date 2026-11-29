# Dzban names on Facebook imports

Both Facebook importers read the first valid optional `dzban=` assignment in
the original post text. The existing import marker is still required.
`co za dzban=Jan Kowalski` supplies the marker and the name together.

An unquoted name runs through the end of its line.
`dzban="Jan Kowalski"` and `dzban=“Jan Kowalski”` allow more text to follow on
the same line. Empty and malformed assignments are skipped.

Save the name on the proposal and carry it through approval to a nullable
article field. Reviewers can correct or clear it at approval. Editors can
correct or clear it on published articles. Repeat imports preserve saved
corrections and intentional clears and leave published articles alone.

Show a `Dzban: Jan Kowalski` pill in the main feed and individual post view
when the article has a name.

When a line contains multiple assignments, the next assignment also ends an
unquoted value. Existing proposals retain their saved value on refresh.
Apify still auto-accepts eligible proposals. An editor can correct those
articles after publication.
