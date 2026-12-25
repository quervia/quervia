package de.quervia.app.planner

import de.quervia.app.data.MapPoint
import de.quervia.app.transit.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Navigation requests as Android Auto, the Assistant and other apps send them. */
class NavigationRequestTest {
    private val dom = MapPoint(50.9413, 6.9583)

    @Test fun navigationUrisDecodePlacesAddressesAndCoordinates() {
        assertEquals(NavigationRequest.Search("Kölner Dom"), navigationRequest("google.navigation:q=K%C3%B6lner+Dom"))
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
            "the Assistant's intent changes nothing",
            NavigationRequest.Search("Kölner Dom", mode = TravelMode.CAR),
            navigationRequest("geo:0,0?mode=d&q=K%C3%B6lner+Dom&intent=navigation")
        )
        assertEquals(
            NavigationRequest.Search("Domplatte", near = dom, mode = TravelMode.WALK),
            navigationRequest("geo:50.9413,6.9583?q=Domplatte&mode=w&intent=navigation")
        )
    }

    @Test fun theLettersOfGooglesDocumentationChooseTheModesQuerviaHas() {
        val letters = mapOf(
            "mode=w" to TravelMode.WALK,
            "mode=b" to TravelMode.BICYCLE,
            "mode=d" to TravelMode.CAR,
            "mode=r" to TravelMode.TRANSIT,
            "mode=W" to TravelMode.WALK,
            "mode=D" to TravelMode.CAR,
            // The first counts, as for the place.
            "mode=w&mode=d" to TravelMode.WALK,
            // A motorcycle and a taxi, which Quervia has no routes for.
            "mode=l" to null,
            "mode=x" to null,
            "mode=" to null,
            "mode=walking" to null,
            "avoid=w" to null
        )
        for ((letter, mode) in letters) {
            val point = NavigationRequest.Point(Endpoint(dom), mode)
            val search = NavigationRequest.Search("Neumarkt", mode = mode)
            assertEquals(letter, search, navigationRequest("google.navigation:q=Neumarkt&$letter"))
            assertEquals(letter, search, navigationRequest("google.navigation:$letter&q=Neumarkt"))
            assertEquals(letter, point, navigationRequest("google.navigation:q=50.9413,6.9583&$letter"))
            assertEquals(letter, search, navigationRequest("geo:0,0?q=Neumarkt&$letter&intent=navigation"))
            assertEquals(letter, point, navigationRequest("geo:50.9413,6.9583?$letter&intent=navigation"))
        }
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
