package app.gumpaper.text

/** A synthetic two-book package in the real schema. The repository holds no ESV text (TEXT-04). */
object TinyPackage {
    val files: Map<String, String> = mapOf(
        "manifest.json" to """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test Bible","abbrev":"TST","edition":"synthetic","books":[{"id":"GEN","name":"Genesis"},{"id":"PSA","name":"Psalms"}]}""",
        "GEN.json" to """{"schema":"gumpaper-bible-text/1","id":"GEN","name":"Genesis","chapters":[{"n":1,"items":[{"k":"h","kind":"section","t":"The Beginning"},{"k":"v","v":1,"plain":"In the beginning.","runs":[{"t":"In the beginning.","br":"p"}]},{"k":"v","v":2,"plain":"And then.","runs":[{"t":"And then."}]}]}]}""",
        "PSA.json" to """{"schema":"gumpaper-bible-text/1","id":"PSA","name":"Psalms","chapters":[{"n":1,"items":[{"k":"v","v":1,"plain":"Blessed is the man","runs":[{"t":"Blessed is the man","br":"p","ind":1}]}]},{"n":2,"items":[{"k":"v","v":1,"plain":"Why do the nations rage","runs":[{"t":"Why do the nations rage","br":"p","ind":1}]},{"k":"h","kind":"section","t":"Mid"},{"k":"v","v":1,"part":2,"plain":"rest","runs":[{"t":"rest"}]},{"k":"v","v":2,"plain":"The kings","runs":[{"t":"The kings","sc":1}]}]}]}""",
    )

    fun reader(override: Map<String, String?> = emptyMap()): (String) -> ByteArray? = { name ->
        (if (name in override) override[name] else files[name])?.toByteArray()
    }
}
