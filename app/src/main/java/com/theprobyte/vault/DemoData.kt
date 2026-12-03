package com.theprobyte.vault

/**
 * The demo vault's made-up contents: enough logins to fill the list and its letter rail, a few with
 * 2FA codes, a card, a note and an identity. Nothing here is real, so screenshots are allowed.
 */
object DemoData {
    fun make(): VaultData {
        val d = VaultData()
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        // Made-up sites under example.com (kept for examples, nobody's real site). Forum's and the
        // Library's addresses are typed wrong on purpose, to show the "not a website" note.
        val logins = listOf(
            Triple("Acme Bank", "sam.rivera", "https://acmebank.example.com"),
            Triple("Airline Miles", "sam@mail.example", "https://flyhigh.example.com"),
            Triple("Bakery Club", "samr", "https://bakeryclub.example.com"),
            Triple("Bike Share", "sam.rivera@mail.example", "https://bikeshare.example.com"),
            Triple("Book Club", "samreads", "https://bookclub.example.com"),
            Triple("Cloud Photos", "sam.rivera@mail.example", "https://photos.example.com"),
            Triple("Coffee Rewards", "sam", "https://coffee.example.com"),
            Triple("Dentist Portal", "srivera", "https://smiles.example.com"),
            Triple("Design Tools", "sam@studio.example", "https://designtools.example.com"),
            Triple("Electric Company", "acct-482913", "https://power.example.com"),
            Triple("Email", "sam.rivera@mail.example", "https://mail.example.com"),
            Triple("Fitness App", "samfit", "https://fit.example.com"),
            Triple("Forum", "rivera_s", "forum.example.con"),
            Triple("Game Store", "SamPlays", "https://games.example.com"),
            Triple("Garden Supply", "sam@mail.example", "https://garden.example.com"),
            Triple("Health Insurance", "S-1029384", "https://health.example.com"),
            Triple("Home Wi-Fi Router", "admin", "https://192.168.1.1"),
            Triple("Library", "card 2291 0048", "library card portal"),
            Triple("Maps", "sam.rivera@mail.example", "https://maps.example.com"),
            Triple("Music", "samlistens", "https://music.example.com"),
            Triple("News", "sam@mail.example", "https://news.example.com"),
            Triple("Notes App", "sam.rivera", "https://notes.example.com"),
            Triple("Online Shop", "sam.rivera@mail.example", "https://shop.example.com"),
            Triple("Phone Carrier", "555-0142", "https://carrier.example.com"),
            Triple("Photo Prints", "sam@mail.example", "https://prints.example.com"),
            Triple("Podcasts", "samhears", "https://pods.example.com"),
            Triple("Recipe Box", "samcooks", "https://recipes.example.com"),
            Triple("School Portal", "srivera7", "https://school.example.com"),
            Triple("Social", "@samrivera", "https://social.example.com"),
            Triple("Streaming", "sam.rivera@mail.example", "https://stream.example.com"),
            Triple("Taxes", "sam.rivera", "https://taxes.example.com"),
            Triple("Train Tickets", "sam@mail.example", "https://rail.example.com"),
            Triple("Video Calls", "sam.rivera", "https://calls.example.com"),
            Triple("Water Utility", "acct-77120", "https://water.example.com"),
            Triple("Work Chat", "sam@studio.example", "https://chat.example.com"),
        )
        val folders = listOf("", "Money", "Work", "Home", "Fun")
        for ((i, t) in logins.withIndex()) {
            val (name, user, site) = t
            val it = Item(name = name, created = now - (40 - i) * day)
            it.updated = now - (i % 9) * day
            it.folder = folders[i % folders.size]
            it.favorite = name in setOf("Email", "Acme Bank", "Work Chat")
            val pw = if (i % 7 == 3) "summer2019" else Generator.characters(Generator.Options(useWords = false, length = 18))
            val l = Login(user, pw)
            l.uris.add(LoginUri(site))
            if (i % 5 == 0) l.totp = "JBSWY3DPEHPK3PXP"
            it.login = l
            d.items.add(it)
        }
        // A few made icons, so the list shows what the icon maker does.
        d.items.first { it.name == "Bakery Club" }.badge = Badge("BC", Badge.COLORS[1], Badge.FILL, Badge.SERIF)
        d.items.first { it.name == "Bike Share" }.badge = Badge("Bike Share", Badge.COLORS[2], Badge.SOFT, Badge.SANS)
        // The library's address isn't a website, but its notes have one: the item page and Password
        // health offer it.
        d.items.first { it.name == "Library" }.notes = "Renew books at https://library.example.com/account"
        d.items.first { it.name == "Book Club" }.badge = Badge("B", Badge.COLORS[6], Badge.FILL, Badge.MONO)
        d.items.add(Item(kind = Kind.CARD, name = "Everyday Visa", folder = "Money").apply {
            card = Card("Sam Rivera", "4111111111111111", "Visa", "08", "2029", "123")
        })
        d.items.add(Item(kind = Kind.NOTE, name = "Wi-Fi for guests", folder = "Home", notes = "Network: Rivera Home\nPassword: bright-otter-lantern"))
        d.items.add(Item(kind = Kind.IDENTITY, name = "Sam Rivera").apply {
            identity = org.json.JSONObject().put("firstName", "Sam").put("lastName", "Rivera").put("city", "Springfield")
        })
        d.items.add(Item(name = "Old forum account", login = Login("sam_old", "hunter2")).apply { deleted = now - 3 * day })
        d.folders.addAll(folders.filter { it.isNotEmpty() })
        return d
    }
}
