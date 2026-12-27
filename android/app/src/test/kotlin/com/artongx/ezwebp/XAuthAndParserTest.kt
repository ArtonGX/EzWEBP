package com.artongx.ezwebp

import com.artongx.ezwebp.core.MediaDownloader
import com.artongx.ezwebp.core.XGraphQlParseResult
import com.artongx.ezwebp.data.XAuthStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XAuthAndParserTest {

    @Test
    fun parseXSession_requiresBothAuthTokenAndCt0() {
        val valid = XAuthStore.parseXSession("lang=en; auth_token=abc123; ct0=xyz789; kdt=foo")
        assertNotNull(valid)
        assertEquals("abc123", valid!!.authToken)
        assertEquals("xyz789", valid.ct0)
        assertTrue(valid.cookieHeader.contains("auth_token=abc123"))
        assertTrue(valid.cookieHeader.contains("ct0=xyz789"))

        assertNull(XAuthStore.parseXSession("lang=en; auth_token=abc123"))
        assertNull(XAuthStore.parseXSession("lang=en; ct0=xyz789"))
        assertNull(XAuthStore.parseXSession("auth_token= ; ct0=xyz789"))
        assertNull(XAuthStore.parseXSession(""))
        assertNull(XAuthStore.parseXSession(null))
    }

    @Test
    fun authRequiredMessage_matchesClearHint() {
        assertEquals(
            "Post not found, private, or age-restricted — sign in to X in Settings to access it.",
            MediaDownloader.X_AUTH_REQUIRED_MSG,
        )
    }

    @Test
    fun parseXGraphQlMedia_tweetDetailSelectsBestMp4AndIsolatesTargetTweet() {
        val json = """
            {
              "data": {
                "threaded_conversation_with_injections_v2": {
                  "instructions": [
                    {
                      "entries": [
                        {
                          "entryId": "tweet-111",
                          "content": {
                            "itemContent": {
                              "tweet_results": {
                                "result": {
                                  "rest_id": "111",
                                  "core": { "user_results": { "result": { "legacy": { "screen_name": "wrong_user" } } } },
                                  "legacy": {
                                    "id_str": "111",
                                    "extended_entities": {
                                      "media": [
                                        {
                                          "type": "video",
                                          "media_url_https": "https://pbs.twimg.com/thumb/wrong.jpg",
                                          "video_info": {
                                            "variants": [
                                              { "content_type": "video/mp4", "bitrate": 832000, "url": "https://video.twimg.com/wrong.mp4" }
                                            ]
                                          }
                                        }
                                      ]
                                    }
                                  }
                                }
                              }
                            }
                          }
                        },
                        {
                          "entryId": "tweet-222",
                          "content": {
                            "itemContent": {
                              "tweet_results": {
                                "result": {
                                  "__typename": "TweetWithVisibilityResults",
                                  "tweet": {
                                    "rest_id": "222",
                                    "core": { "user_results": { "result": { "core": { "screen_name": "right_user" } } } },
                                    "legacy": {
                                      "id_str": "222",
                                      "extended_entities": {
                                        "media": [
                                          {
                                            "type": "video",
                                            "media_url_https": "https://pbs.twimg.com/thumb/target.jpg",
                                            "video_info": {
                                              "variants": [
                                                { "content_type": "application/x-mpegURL", "url": "https://video.twimg.com/playlist.m3u8" },
                                                { "content_type": "video/mp4", "bitrate": 256000, "url": "https://video.twimg.com/low.mp4" },
                                                { "content_type": "video/mp4", "bitrate": 2176000, "url": "https://video.twimg.com/high.mp4" }
                                              ]
                                            }
                                          }
                                        ]
                                      }
                                    }
                                  }
                                }
                              }
                            }
                          }
                        }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val result = MediaDownloader.parseXGraphQlMedia(json, "222")
        assertTrue(result is XGraphQlParseResult.Clips)
        val clips = (result as XGraphQlParseResult.Clips)
        assertEquals("right_user_222", clips.baseTitle)
        assertEquals(1, clips.clips.size)
        assertEquals("https://video.twimg.com/high.mp4", clips.clips[0].url)
        assertEquals("mp4", clips.clips[0].extension)
        assertFalse(clips.clips[0].isGif)
    }

    @Test
    fun parseXGraphQlMedia_handlesAnimatedGifWithZeroBitrateAndMultiClip() {
        val json = """
            {
              "data": {
                "tweetResult": {
                  "result": {
                    "rest_id": "333",
                    "core": { "user_results": { "result": { "legacy": { "screen_name": "gif_author" } } } },
                    "legacy": {
                      "id_str": "333",
                      "extended_entities": {
                        "media": [
                          {
                            "type": "animated_gif",
                            "media_url_https": "https://pbs.twimg.com/tweet_video_thumb/a.jpg",
                            "video_info": {
                              "variants": [
                                { "content_type": "video/mp4", "bitrate": 0, "url": "https://video.twimg.com/tweet_video/a.mp4" }
                              ]
                            }
                          },
                          {
                            "type": "photo",
                            "media_url_https": "https://pbs.twimg.com/media/b.png?format=png"
                          }
                        ]
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val result = MediaDownloader.parseXGraphQlMedia(json, "333")
        assertTrue(result is XGraphQlParseResult.Clips)
        val clips = (result as XGraphQlParseResult.Clips).clips
        assertEquals(2, clips.size)
        assertEquals("https://video.twimg.com/tweet_video/a.mp4", clips[0].url)
        assertTrue(clips[0].isGif)
        assertEquals("mp4", clips[0].extension)
        assertEquals("https://pbs.twimg.com/media/b.png?format=png", clips[1].url)
        assertEquals("png", clips[1].extension)
        assertFalse(clips[1].isGif)
    }

    @Test
    fun parseXGraphQlMedia_detectsTombstoneAndUnavailable() {
        val tombstone = """
            {
              "data": {
                "tweetResult": {
                  "result": {
                    "__typename": "TweetTombstone",
                    "tombstone": {
                      "text": { "text": "Age-restricted adult content. Log in to view." }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val res1 = MediaDownloader.parseXGraphQlMedia(tombstone, "444")
        assertTrue(res1 is XGraphQlParseResult.Unavailable)
        assertTrue((res1 as XGraphQlParseResult.Unavailable).requiresAuth)

        val unavailable = """
            {
              "data": {
                "tweetResult": {
                  "result": {
                    "__typename": "TweetUnavailable",
                    "reason": "NsfwLoggedOut"
                  }
                }
              }
            }
        """.trimIndent()

        val res2 = MediaDownloader.parseXGraphQlMedia(unavailable, "555")
        assertTrue(res2 is XGraphQlParseResult.Unavailable)
        assertTrue((res2 as XGraphQlParseResult.Unavailable).requiresAuth)
    }
}
