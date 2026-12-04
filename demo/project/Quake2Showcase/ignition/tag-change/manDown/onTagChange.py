def onTagChange(initialChange, newValue, previousValue, event, executionCount):
	# The featured player died and the line tripped: an ordinary Ignition script reacting to the game.
	# On the trip itself (Line/ManDown going true), so a level restarted or a count reset never fires it
	if initialChange or newValue.value is None or not newValue.value:
		return
	if previousValue is not None and previousValue.value:
		return
	why = system.tag.readBlocking(["[GameQuake2]DemoPlant/Line/DownDetail"])[0].value or ""
	payload = {"title": "MAN DOWN", "text": u"Player 1 is down%s. Line tripped." % ((u": " + why.lower()) if why else u"")}
	for s in system.perspective.getSessionInfo(projectFilter="Quake2Showcase"):
		try:
			system.perspective.sendMessage("gameToast", payload, scope="session", sessionId=s.id)
		except:
			pass   # a session closing meanwhile: the others still get theirs
