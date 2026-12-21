package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Navigation requests as Android Auto, the Assistant and other apps send them. */
class NavigationRequestTest {
    private val dom = MapPoint(50.9413, 6.9583)

    @Test fun navigationUrisDecodePlacesAddressesAndCoordinates() {
        assertEquals(NavigationRequest.Search("Kölner Dom"), navigationRequest("google.navigation:mode=d&q=K%C3%B6lner+Dom"))
        assertEquals(NavigationRequest.Search("Roncalliplatz 4"), navigationRequest("geo:0,0?address=Roncalliplatz%204"))
        assertEquals(NavigationRequest.Point(Endpoint(dom)), navigationRequest("google.navigation:q=50.9413%2C6.9583"))
        assertNull(navigationRequest("google.navigation:q=%ZZ"))
    }

    @Test fun pointsBecomeDestinations() {
        assertEquals(NavigationRequest.Point(Endpoint(dom)), navigationRequest("geo:50.9413,6.9583"))
        assertEquals(NavigationRequest.Point(Endpoint(dom)), navigationRequest("geo:50.9413,6.9583?entry=assistant"))
        assertEquals(
            NavigationRequest.Point(Endpoint(dom, "Kölner Dom")),
            navigationRequest("geo:0,0?q=50.9413,6.9583(K%C3%B6lner%20Dom)")
        )
    }

    @Test fun placesAreSearchedNearThePositionTheRequestNames() {
        assertEquals(NavigationRequest.Search("Roncalliplatz 4, Köln"), navigationRequest("geo:0,0?q=Roncalliplatz+4%2C+K%C3%B6ln"))
        assertEquals(
            "the Assistant's travel mode and intent change nothing",
            NavigationRequest.Search("Kölner Dom"),
            navigationRequest("geo:0,0?mode=d&q=K%C3%B6lner+Dom&intent=navigation")
        )
        assertEquals(
            NavigationRequest.Search("Domplatte", near = dom),
            navigationRequest("geo:50.9413,6.9583?q=Domplatte&mode=w&intent=navigation")
        )
    }

    @Test fun anythingElseIsNoDestination() {
        assertNull("no place in it", navigationRequest("geo:0,0"))
        assertNull(navigationRequest("geo:0,0?q="))
        assertNull(navigationRequest("geo:95,7"))
        assertNull(navigationRequest("geo:Dom"))
        assertNull(navigationRequest("geo:1,2,3"))
        assertNull(navigationRequest("geo.action:?act=mute"))
        assertNull(navigationRequest("https://quervia.de/route"))
        assertNull(navigationRequest(null))
    }
}
