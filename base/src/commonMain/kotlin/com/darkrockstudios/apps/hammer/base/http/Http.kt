package com.darkrockstudios.apps.hammer.base.http

const val AUTH_REALM = "User Resources"

const val HAMMER_PROTOCOL_HEADER = "X-Hammer-Protocol-Version"
const val HAMMER_PROTOCOL_VERSION = 4
const val HEADER_SERVER_VERSION = "X-Server-Version"
const val HEADER_CLIENT_VERSION = "X-Client-Version"
const val HEADER_SYNC_ID = "X-Sync-Id"
const val HEADER_ENTITY_HASH = "X-Entity-Hash"
const val HEADER_ENTITY_BAG_HASH = "X-Entity-Bag-Hash"
const val HEADER_ORIGINAL_HASH = "X-Original-Hash"
const val HEADER_ENTITY_TYPE = "X-Entity-Type"

const val API_ROUTE_PREFIX = "api"

/** HTTP 451: account creation is gated on accepting the server's Terms of Service. */
const val HTTP_STATUS_TERMS_OF_SERVICE = 451