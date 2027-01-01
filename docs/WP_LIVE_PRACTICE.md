# WP Lab live practice controls

The signed/paired WutBrowser transport can move an observed ball in the real offline practice editor and rotate the cue without shooting. Changing menus or temporarily ending observation detaches the controller, not the owner's paired approval; re-opening an observation makes the same approved peer ready again. Explicit owner stop remains persistent and authenticated peer lease checks still apply.

* `getBoard` exposes `frameId`, `practiceReady`, `editorOpen`, `aimReady`, and `aimDeg` in degrees. The move control requires the visually verified offline practice editor; open it on the game first. Cue rotation also recognizes the offline practice HUD with the editor closed, with independent cue and aim angles.
* `movePracticeBall` requires `{frameId,ballIndex,x,y}`; `ballIndex` is the zero-based index in the observed non-remembered balls array. Coordinates are table-height units: x 0..2, y 0..1.
* `aimPracticeCue` requires `{frameId,angleDeg}` with a clockwise screen-coordinate angle in degrees.
* Both mutations require current profile revision and experiment authorization. They queue one operation and respond `{operationId,phase:"PENDING"}`. Poll `getPracticeAction` with `{operationId}` and revision -1 for camera-verified `CONFIRMED` (includes observed position or angle) or `FAILED` (reason and any observed final measurements). Gesture dispatch is not confirmation.
* Stale or changed table geometry, ambiguous ball identity, online/unknown practice state, obscured controls, expired or revoked pairing and unavailable screen capture never dispatch a touch. The requested position must be outside pockets and separated from other balls. Angles use measured feedback; no shot is fired.
* If capture or game state is unavailable, do not tell the user their pairing was revoked. Wait for fresh observations; actual owner revocation is separate. Android MediaProjection consent cannot be recreated by the web connection.

Physical device behavior (including gesture offset and offline HUD detection on new table skins) must be checked against real game recordings. The local regression suite exercises protocol scope and detached-observer behavior, not real Android gestures.
