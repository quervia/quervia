package de.quervia.app.data

import de.quervia.app.planner.Endpoint
import de.quervia.app.transit.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal const val ZOO_TO_DOM = "from=50.9584%2C6.9739&fromName=K%C3%B6lner+Zoo&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom&mode=bicycle"

/** The links the website writes (web/src/share.ts, checked there by web/tests/share.spec.ts) open the same route here. */
class RouteLinkTest {
    private val zoo = Endpoint(MapPoint(50.9584, 6.9739), "Kölner Zoo")
    private val dom = Endpoint(MapPoint(50.9413, 6.9583), "Kölner Dom")
    private val fragment = ZOO_TO_DOM

    @Test fun `a link from the website gives its start, destination and mode`() {
        assertEquals(SharedRoute(zoo, dom, TravelMode.BICYCLE), RouteLink.parse("https://quervia.de/route#$fragment"))
        assertEquals(
            SharedRoute(zoo, dom, TravelMode.TRANSIT),
            RouteLink.parse("https://quervia.de/route#${fragment.replace("bicycle", "transit")}")
        )
        // A scanned code may write scheme and host in capitals.
        assertEquals(SharedRoute(zoo, dom, TravelMode.BICYCLE), RouteLink.parse("HTTPS://QUERVIA.DE/route#$fragment"))
    }

    @Test fun `each mode of a link opens that mode, any other the bicycle`() {
        val modes = mapOf(
            "bicycle" to TravelMode.BICYCLE,
            "transit" to TravelMode.TRANSIT,
            "car" to TravelMode.CAR,
            "walk" to TravelMode.WALK,
            "boat" to TravelMode.BICYCLE,
            "" to TravelMode.BICYCLE
        )
        for ((name, mode) in modes) {
            val written = fragment.replace("mode=bicycle", "mode=$name")
            assertEquals(name, SharedRoute(zoo, dom, mode), RouteLink.parse("https://quervia.de/route#$written"))
            assertEquals(name, SharedRoute(zoo, dom, mode), RouteLink.parse("https://quervia.de/route", written))
        }
    }

    @Test fun `the website's intent link passes the route as an extra`() {
        assertEquals(SharedRoute(zoo, dom, TravelMode.BICYCLE), RouteLink.parse("https://quervia.de/route", fragment))
        // The link's own part wins over an extra.
        assertEquals(TravelMode.TRANSIT, RouteLink.parse("https://quervia.de/route#to=50.9413%2C6.9583&mode=transit", fragment)?.mode)
        assertEquals(TravelMode.CAR, RouteLink.parse("https://quervia.de/route#to=50.9413%2C6.9583&mode=car")?.mode)
    }

    @Test fun `stations, names and missing parts are read as the website writes them`() {
        val route = RouteLink.parse(
            "https://quervia.de/route#from=50.9429%2C6.9589&fromName=K%C3%B6ln+Hbf&fromStation=1&to=-33.85%2C151.2&mode=car"
        )
        assertEquals(
            SharedRoute(
                Endpoint(MapPoint(50.9429, 6.9589), "Köln Hbf", station = true),
                Endpoint(MapPoint(-33.85, 151.2)),
                TravelMode.CAR
            ),
            route
        )
        assertEquals(
            SharedRoute(null, dom, TravelMode.BICYCLE),
            RouteLink.parse("https://quervia.de/route#to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom")
        )
        assertEquals("x".repeat(200), RouteLink.parse("https://quervia.de/route#to=1%2C2&toName=${"x".repeat(300)}")?.destination?.label)
        assertNull(RouteLink.parse("https://quervia.de/route#to=1%2C2&toName=+++")?.destination?.label)
    }

    @Test fun `a broken start only drops the start, a broken destination the route`() {
        assertEquals(
            SharedRoute(null, dom, TravelMode.BICYCLE),
            RouteLink.parse("https://quervia.de/route#from=95%2C7&fromName=Zu+weit&to=50.9413%2C6.9583&toName=K%C3%B6lner+Dom")
        )
        val broken = listOf(
            "", "to=", "to=50.9413", "to=91%2C7", "to=50%2C181", "to=50.12345678%2C7", "to=1e1%2C7", "to=%E0%A4%A%2C7", "to=50%2C7%2C8"
        )
        for (to in broken) {
            assertNull(to, RouteLink.parse("https://quervia.de/route#$to"))
        }
    }

    @Test fun `only the website's route address is a route link`() {
        for (link in listOf(
            null, "", "http://quervia.de/route#$fragment", "https://quervia.de/#$fragment", "https://quervia.de/route/x#$fragment",
            "https://quervia.de/route?x=1#$fragment", "https://quervia.de:8443/route#$fragment", "https://evil@quervia.de/route#$fragment",
            "https://quervia.de.example/route#$fragment", "https://www.quervia.de/route#$fragment", "quervia.de/route#$fragment"
        )) {
            assertNull(link, RouteLink.parse(link, fragment))
        }
    }
}
