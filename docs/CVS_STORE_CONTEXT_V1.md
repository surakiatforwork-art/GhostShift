# CVS store context v1
- CVS invokes Android ACTION_VIEW on explicit package (browser intent URI).
- Keeper: imagekeeper://branch?v=1&source=phantom-cvs&requestId=<uuid>&account=7-ELEVEN&branchCode=00497&shopName=<encoded>
- GhostShift: ghostshift://branch?v=1&source=sme-cvs&requestId=<uuid>&account=7-ELEVEN&branchCode=00497&shopName=<encoded>
- URL-encode every value; source phantom-cvs or sme-cvs. Generate one UUID per explicit GhostShift action; reuse on retry. Never send credentials.
- Keeper finds exact existing account+code; optional requestId for legacy compatibility; no branch creation or writes. Unsafe screen rejects without disrupting work.
- GhostShift requires requestId, accepts only the two CVS source labels, atomically inserts an empty IN/OUT pair and receipt. Duplicate request is a no-op even after deletion; distinct IDs allow new work. Queues while existing camera/dialog/settings screen is open.
- Source is a descriptive label, not authentication. External links cannot capture, export, delete, change timers or update CVS. Use explicit package for dispatch.
- No new buttons; existing manual workflows remain.
