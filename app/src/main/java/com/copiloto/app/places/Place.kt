package com.copiloto.app.places

/** A saved destination. [address] is free text: Maps and Waze geocode it themselves. */
data class Place(val id: String, val name: String, val address: String, val icon: String = "star")
