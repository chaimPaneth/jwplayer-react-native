//
//  RNJWPlayerViewController.m
//  RNJWPlayer
//
//  Created by Chaim Paneth on 3/30/22.
//

import UIKit
import AVFoundation
import AVKit
import MediaPlayer
import React
import JWPlayerKit

#if USE_GOOGLE_CAST
    import GoogleCast
#endif

class RNJWPlayerViewController : JWPlayerViewController, JWPlayerViewControllerFullScreenDelegate,
                                 JWPlayerViewControllerUIDelegate, JWPlayerViewControllerRelatedDelegate,
                                    JWDRMContentKeyDataSource {

    var parentView:RNJWPlayerView!

    func setDelegates() {
        self.fullScreenDelegate = self
        self.uiDelegate = self
        self.relatedDelegate = self
//        self.playerView.delegate = self
//        self.player.delegate = self
//        self.player.playbackStateDelegate = self
//        self.player.adDelegate = self
//        self.player.avDelegate = self
        self.player.contentKeyDataSource = self
    }

    func removeDelegates() {
        self.fullScreenDelegate = nil
        self.uiDelegate = nil
        self.relatedDelegate = nil
//        self.playerView.delegate = nil
//        self.player.delegate = nil
//        self.player.playbackStateDelegate = nil
//        self.player.adDelegate = nil
//        self.player.avDelegate = nil
        self.player.contentKeyDataSource = nil
    }

    // Forwards JWPlayerKit's modal presentations (quality / audio / captions
    // menus, related items, etc.) up to the top-most view controller in the
    // key window so they draw over host chrome like UITabBarController. See
    // GitHub issue #93. Falls back to super.present when self is already the
    // topmost (e.g. when JW fullscreen is the topmost presented VC).
    override func present(_ viewControllerToPresent: UIViewController, animated flag: Bool, completion: (() -> Void)? = nil) {
        assert(Thread.isMainThread, "RNJWPlayerViewController.present must be called on the main thread")
        if let top = Self.topMostViewController(), top !== self {
            top.present(viewControllerToPresent, animated: flag, completion: completion)
        } else {
            super.present(viewControllerToPresent, animated: flag, completion: completion)
        }
    }

    private static func topMostViewController() -> UIViewController? {
        let keyWindow = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap { $0.windows }
            .first(where: { $0.isKeyWindow })
        var top = keyWindow?.rootViewController
        while let presented = top?.presentedViewController {
            top = presented
        }
        return top
    }

    // MARK: - JWPlayer Delegate

    override func jwplayerIsReady(_ player:JWPlayer) {
        super.jwplayerIsReady(player)

        parentView?.settingConfig = false
        parentView?.onPlayerReady?([:])

        if parentView?.pendingConfig == true && (parentView?.currentConfig != nil) {
            parentView?.setConfig(parentView!.currentConfig)
        }
    }

    override func jwplayer(_ player:JWPlayer, failedWithError code:UInt, message:String) {
        super.jwplayer(player, failedWithError:code, message:message)
        parentView?.onPlayerError?(["error": message, "errorCode": code, "description": message])
        parentView?.playerFailed = true
    }

    override func jwplayer(_ player:JWPlayer, failedWithSetupError code:UInt, message:String) {
        super.jwplayer(player, failedWithSetupError:code, message:message)
        parentView?.onSetupPlayerError?(["errorMessage": message, "errorCode": code])
        parentView?.playerFailed = true
    }

    override func jwplayer(_ player:JWPlayer, encounteredWarning code:UInt, message:String) {
        super.jwplayer(player, encounteredWarning:code, message:message)
        parentView?.onPlayerWarning?(["warning": message, "code": code])
    }

    override func jwplayer(_ player:JWPlayer, encounteredAdError code:UInt, message:String) {
        super.jwplayer(player, encounteredAdError:code, message:message)
        parentView?.onPlayerAdError?(["error": message, "code": code])
    }


    override func jwplayer(_ player:JWPlayer, encounteredAdWarning code:UInt, message:String) {
        super.jwplayer(player, encounteredAdWarning:code, message:message)
        parentView?.onPlayerAdWarning?(["warning": message, "code": code])
    }


    // MARK: - JWPlayer View Delegate

    override func playerView(_ view:JWPlayerView, sizeChangedFrom oldSize:CGSize, to newSize:CGSize) {
        let oldSizeDict: [String: Any] = [
            "width": oldSize.width,
            "height": oldSize.height
        ]

        let newSizeDict: [String: Any] = [
            "width": newSize.width,
            "height": newSize.height
        ]

        let sizesDict: [String: Any] = [
            "oldSize": oldSizeDict,
            "newSize": newSizeDict
        ]

        do {
            let data = try JSONSerialization.data(withJSONObject: sizesDict, options: .prettyPrinted)
            parentView?.onPlayerSizeChange?(["sizes": data])
        } catch {
            JWLog.e("Error converting dictionary to JSON data: \(error)")
        }
    }

    // MARK: - JWPlayer View Controller Delegate

    func playerViewController(_ controller:JWPlayerViewController, sizeChangedFrom oldSize:CGSize, to newSize:CGSize) {
        let oldSizeDict: [String: Any] = [
            "width": oldSize.width,
            "height": oldSize.height
        ]

        let newSizeDict: [String: Any] = [
            "width": newSize.width,
            "height": newSize.height
        ]

        let sizesDict: [String: Any] = [
            "oldSize": oldSizeDict,
            "newSize": newSizeDict
        ]

        do {
            let data = try JSONSerialization.data(withJSONObject: sizesDict, options: .prettyPrinted)
            parentView?.onPlayerSizeChange?(["sizes": data])
        } catch {
            JWLog.e("Error converting dictionary to JSON data: \(error)")
        }
    }

    func playerViewController(_ controller:JWPlayerViewController, screenTappedAt position:CGPoint) {
        parentView?.onScreenTapped?(["x": position.x, "y": position.y])
    }

    // MARK: JWPlayerViewControllerUIDelegate
    func playerViewController(_ controller:JWPlayerViewController, controlBarVisibilityChanged isVisible:Bool, frame:CGRect) {
        parentView?.onControlBarVisible?(["visible": isVisible])
    }

    // MARK: - JWPlayerViewControllerFullScreenDelegate
    func playerViewControllerWillGoFullScreen(_ controller:JWPlayerViewController) -> JWFullScreenViewController? {
        parentView?.onFullScreenRequested?([:])
        // Fixes JWPlayerKit fullscreen size and iPhone Duo orientation (see the class docs).
        return RNJWFullScreenViewController()
    }

    func playerViewControllerDidGoFullScreen(_ controller:JWPlayerViewController) {
        parentView?.onFullScreen?([:])
    }

    // The SDK calls both the plain and the `reason:` variants of the dismiss
    // callbacks for every exit. Emit from the `reason:` variants only so JS sees
    // each event once, with the reason attached.
    func playerViewControllerWillDismissFullScreen(_ controller:JWPlayerViewController) {
    }

    func playerViewControllerDidDismissFullScreen(_ controller:JWPlayerViewController) {
    }

    func playerViewControllerWillDismissFullScreen(_ controller:JWPlayerViewController, reason: JWFullScreenExitReason) {
        parentView?.onFullScreenExitRequested?(["reason": Self.fullScreenExitReasonName(reason)])
    }

    func playerViewControllerDidDismissFullScreen(_ controller:JWPlayerViewController, reason: JWFullScreenExitReason) {
        parentView?.onFullScreenExit?(["reason": Self.fullScreenExitReasonName(reason)])
    }

    /// Stable string names for `JWFullScreenExitReason`, matching the
    /// `FullScreenExitReason` union in index.d.ts.
    private static func fullScreenExitReasonName(_ reason: JWFullScreenExitReason) -> String {
        switch reason {
        case .unknown: return "unknown"
        case .userTappedDismissButton: return "userTappedDismissButton"
        case .userTappedToggleButton: return "userTappedToggleButton"
        case .userSwipedDown: return "userSwipedDown"
        case .orientationChange: return "orientationChange"
        case .appBackgrounded: return "appBackgrounded"
        case .pictureInPictureInitiated: return "pictureInPictureInitiated"
        case .contentComplete: return "contentComplete"
        case .adBreakEnd: return "adBreakEnd"
        case .playbackError: return "playbackError"
        case .external: return "external"
        @unknown default: return "unknown"
        }
    }

	// MARK: JWPlayerViewControllerRelatedDelegate
	
    func playerViewController(_ controller:JWPlayerViewController, relatedMenuClosedWithMethod method:JWRelatedInteraction) {

    }

    func playerViewController(_ controller: JWPlayerKit.JWPlayerViewController, relatedMenuOpenedWithItems items: [JWPlayerKit.JWPlayerItem], withMethod method: JWPlayerKit.JWRelatedInteraction) {

    }

    func playerViewController(_ controller: JWPlayerKit.JWPlayerViewController, relatedItemBeganPlaying item: JWPlayerKit.JWPlayerItem, atIndex index: Int, withMethod method: JWPlayerKit.JWRelatedMethod) {

    }

    // MARK: Time events

    override func onAdTimeEvent(_ time:JWTimeData) {
        super.onAdTimeEvent(time)
        parentView?.onAdTime?(["position": time.position, "duration": time.duration])
    }

    override func onMediaTimeEvent(_ time:JWTimeData) {
        super.onMediaTimeEvent(time)
        parentView?.onTime?(["position": time.position, "duration": time.duration])
    }

    // MARK: - DRM Delegate

    func contentIdentifierForURL(_ url: URL, completionHandler handler: @escaping (Data?) -> Void) {
        let data:Data! = url.host?.data(using: String.Encoding.utf8)
        handler(data)
    }

    func appIdentifierForURL(_ url: URL, completionHandler handler: @escaping (Data?) -> Void) {
        guard let fairplayCertUrlString = parentView?.fairplayCertUrl, let fairplayCertUrl = URL(string: fairplayCertUrlString) else {
            handler(nil)
            return
        }

        let request = URLRequest(url: fairplayCertUrl)
        let task = URLSession.shared.dataTask(with: request) { (data, response, error) in
            if let error = error {
                JWLog.e("Error fetching FairPlay certificate: \(error.localizedDescription)")
                handler(nil)
                return
            }
            
            handler(data)
        }
        task.resume()
    }

    func contentKeyWithSPCData(_ spcData: Data, completionHandler handler: @escaping (Data?, Date?, String?) -> Void) {
        guard let processSpcUrlString = parentView?.processSpcUrl else {
            handler(nil, nil, nil)
            return
        }

        guard let processSpcUrl = URL(string: processSpcUrlString) else {
            handler(nil, nil, nil)
            return
        }

        let ckcRequest = NSMutableURLRequest(url: processSpcUrl)
        ckcRequest.httpMethod = "POST"
        ckcRequest.httpBody = spcData
        ckcRequest.addValue("application/octet-stream", forHTTPHeaderField: "Content-Type")

        URLSession.shared.dataTask(with: ckcRequest as URLRequest) { (data, response, error) in
            if let error = error {
                JWLog.e("Error fetching FairPlay license: \(error.localizedDescription)")
                handler(nil, nil, nil)
                return
            }

            if let httpResponse = response as? HTTPURLResponse, httpResponse.statusCode != 200 {
                handler(nil, nil, nil)
                return
            }

            if let data = data {
                handler(data, nil, "application/octet-stream")
            } else {
                handler(nil, nil, nil)
            }
        }.resume()
    }

    // MARK: - AV Picture In Picture Delegate

    override func observeValue(forKeyPath keyPath: String?, of object: Any?, change: [NSKeyValueChangeKey : Any]?, context: UnsafeMutableRawPointer?) {
        super.observeValue(forKeyPath: keyPath, of: object, change: change, context: context)
//        if (keyPath == "playbackLikelyToKeepUp") {
//            parentView?.playerViewController.player.play()
//        }
    }

    override func pictureInPictureControllerDidStopPictureInPicture(_ pictureInPictureController:AVPictureInPictureController) {
        super.pictureInPictureControllerDidStopPictureInPicture(pictureInPictureController)
        // Forward to parent view to handle pending config changes
        parentView?.pictureInPictureControllerDidStopPictureInPicture(pictureInPictureController)
    }

    override func pictureInPictureControllerDidStartPictureInPicture(_ pictureInPictureController:AVPictureInPictureController) {
        super.pictureInPictureControllerDidStartPictureInPicture(pictureInPictureController)
        // Forward to parent view for logging/tracking
        parentView?.pictureInPictureControllerDidStartPictureInPicture(pictureInPictureController)
    }

    override func pictureInPictureControllerWillStopPictureInPicture(_ pictureInPictureController:AVPictureInPictureController) {
        super.pictureInPictureControllerWillStopPictureInPicture(pictureInPictureController)
        // Forward to parent view for logging/tracking
        parentView?.pictureInPictureControllerWillStopPictureInPicture(pictureInPictureController)
    }

    override func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, failedToStartPictureInPictureWithError error: Error) {
        super.pictureInPictureController(pictureInPictureController, failedToStartPictureInPictureWithError: error)
        // Forward to parent view for error handling
        parentView?.pictureInPictureController(pictureInPictureController, failedToStartPictureInPictureWithError: error)
    }

    override func pictureInPictureControllerWillStartPictureInPicture(_ pictureInPictureController:AVPictureInPictureController) {
        super.pictureInPictureControllerWillStartPictureInPicture(pictureInPictureController)
        // Forward to parent view for logging/tracking
        parentView?.pictureInPictureControllerWillStartPictureInPicture(pictureInPictureController)
    }

    override func pictureInPictureController(_ pictureInPictureController:AVPictureInPictureController, restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler:@escaping (Bool) -> Void) {
        super.pictureInPictureController(pictureInPictureController, restoreUserInterfaceForPictureInPictureStopWithCompletionHandler: completionHandler)
        // Forward to parent view
        parentView?.pictureInPictureController(pictureInPictureController, restoreUserInterfaceForPictureInPictureStopWithCompletionHandler: completionHandler)
    }

    // MARK: - JWPlayer State Delegate

    override func jwplayer(_ player:JWPlayer, isBufferingWithReason reason:JWBufferReason) {
        super.jwplayer(player, isBufferingWithReason:reason)
        parentView?.onBuffer?([:])
    }

    override func jwplayer(_ player:JWPlayer, updatedBuffer percent:Double, position time:JWTimeData) {
        super.jwplayer(player, updatedBuffer:percent, position:time)
        parentView?.onUpdateBuffer?(["percent": percent, "position": time as Any])
    }

    override func jwplayer(_ player:JWPlayer, didFinishLoadingWithTime loadTime:TimeInterval) {
        super.jwplayer(player, didFinishLoadingWithTime:loadTime)
        parentView?.onLoaded?(["loadTime":loadTime])
    }

    override func jwplayer(_ player:JWPlayer, isAttemptingToPlay playlistItem:JWPlayerItem, reason:JWPlayReason) {
        super.jwplayer(player, isAttemptingToPlay:playlistItem, reason:reason)
        parentView?.onAttemptPlay?([:])
    }

    override func jwplayer(_ player:JWPlayer, isPlayingWithReason reason:JWPlayReason) {
        super.jwplayer(player, isPlayingWithReason:reason)

        // Explicitly sync MPNowPlayingInfoCenter playback state so the CarPlay
        // Now Playing button updates when play is triggered from the phone UI.
        // On simulator the audio session doesn't fully activate, so iOS never
        // infers the playing state on its own — this is the required explicit signal.
        MPNowPlayingInfoCenter.default().playbackState = .playing

        parentView?.onPlay?([:])

        parentView?.userPaused = false
        parentView?.wasInterrupted = false

        // Playback started and the player is on screen — arm auto-PIP-on-background.
        parentView?.enableAutomaticPipIfPossible()
        // Keep a video item's audio playing if the app is backgrounded without PiP.
        parentView?.applyBackgroundPlaybackPolicy()
    }

    override func jwplayer(_ player:JWPlayer, willPlayWithReason reason:JWPlayReason) {
        super.jwplayer(player, willPlayWithReason:reason)
        parentView?.onBeforePlay?([:])
    }

    override func jwplayer(_ player:JWPlayer, didPauseWithReason reason:JWPauseReason) {
        super.jwplayer(player, didPauseWithReason:reason)

        // Mirror the explicit state sync from isPlayingWithReason above.
        MPNowPlayingInfoCenter.default().playbackState = .paused

        parentView?.onPause?([:])

        if let wasInterrupted = parentView?.wasInterrupted {
            if !wasInterrupted {
                parentView?.userPaused = true
            }
        }
    }

    override func jwplayer(_ player:JWPlayer, didBecomeIdleWithReason reason:JWIdleReason) {
        super.jwplayer(player, didBecomeIdleWithReason:reason)
        parentView?.onIdle?([:])
    }

    override func jwplayer(_ player:JWPlayer, isVisible:Bool) {
        super.jwplayer(player, isVisible:isVisible)
        parentView?.onVisible?(["visible": isVisible])
    }

    override func jwplayerContentWillComplete(_ player:JWPlayer) {
        super.jwplayerContentWillComplete(player)
        parentView?.onBeforeComplete?([:])
    }

    override func jwplayerContentDidComplete(_ player:JWPlayer) {
        super.jwplayerContentDidComplete(player)
        parentView?.onComplete?([:])
    }

    override func jwplayer(_ player:JWPlayer, didLoadPlaylistItem item:JWPlayerItem, at index:UInt) {
        super.jwplayer(player, didLoadPlaylistItem: item, at: index)
        parentView?.playlistItemDidLoad()

//        var sourceDict: [String: Any] = [:]
//        var file: String?
//
//        for source in item.videoSources {
//            sourceDict["file"] = source.file?.absoluteString
//            sourceDict["label"] = source.label
//            sourceDict["default"] = source.defaultVideo
//
//            if source.defaultVideo {
//                file = source.file?.absoluteString
//            }
//        }
//
//        var schedDict: [String: Any] = [:]
//
//        if let schedules = item.adSchedule {
//            for sched in schedules {
//                schedDict["offset"] = sched.offset
//                schedDict["tags"] = sched.tags
//                schedDict["type"] = sched.type
//            }
//        }
//
//        var trackDict: [String: Any] = [:]
//
//        if let tracks = item.mediaTracks {
//            for track in tracks {
//                trackDict["file"] = track.file?.absoluteString
//                trackDict["label"] = track.label
//                trackDict["default"] = track.defaultTrack
//            }
//        }
//
//        let itemDict: [String: Any] = [
//            "file": file ?? "",
//            "mediaId": item.mediaId as Any,
//            "title": item.title as Any,
//            "description": item.description,
//            "image": item.posterImage?.absoluteString ?? "",
//            "startTime": item.startTime,
//            "adVmap": item.vmapURL?.absoluteString ?? "",
//            "recommendations": item.recommendations?.absoluteString ?? "",
//            "sources": sourceDict,
//            "adSchedule": schedDict,
//            "tracks": trackDict
//        ]

        do {
            let data:Data! = try JSONSerialization.data(withJSONObject: item.toJSONObject(), options:.prettyPrinted)

            parentView?.onPlaylistItem?(["playlistItem": String(data:data, encoding:String.Encoding.utf8) as Any, "index": index])
        } catch {
            JWLog.e("Error converting dictionary to JSON data: \(error)")
        }

//        item.addObserver(self, forKeyPath:"playbackLikelyToKeepUp", options:.new, context:nil)
    }

    override func jwplayer(_ player:JWPlayer, didLoadPlaylist playlist:[JWPlayerItem]) {
        super.jwplayer(player, didLoadPlaylist: playlist)

        let playlistArray:NSMutableArray! = NSMutableArray()

        for item in playlist {
//            var file:String!
//
//            var sourceDict: [String: Any] = [:]
//
//            for source in item?.videoSources ?? [] {
//                sourceDict["file"] = source.file?.absoluteString
//                sourceDict["label"] = source.label
//                sourceDict["default"] = source.defaultVideo
//
//                if source.defaultVideo {
//                    file = source.file?.absoluteString ?? ""
//                }
//            }
//
//            var schedDict: [String: Any] = [:]
//            if let adSchedule = item?.adSchedule {
//                for sched in adSchedule {
//                    schedDict["offset"] = sched.offset
//                    schedDict["tags"] = sched.tags
//                    schedDict["type"] = sched.type
//                }
//            }
//
//            var trackDict: [String: Any] = [:]
//
//            if let mediaTracks = item?.mediaTracks {
//                for track in mediaTracks {
//                    trackDict["file"] = track.file?.absoluteString
//                    trackDict["label"] = track.label
//                    trackDict["default"] = track.defaultTrack
//                }
//            }
//
//            let itemDict: [String: Any] = [
//                "file": file ?? "",
//                "mediaId": item?.mediaId ?? "",
//                "title": item?.title ?? "",
//                "description": item?.description ?? "",
//                "image": item?.posterImage?.absoluteString ?? "",
//                "startTime": item?.startTime ?? 0,
//                "adVmap": item?.vmapURL?.absoluteString ?? "",
//                "recommendations": item?.recommendations?.absoluteString ?? "",
//                "sources": sourceDict as Any,
//                "adSchedule": trackDict,
//                "tracks": schedDict
//            ]

            playlistArray.add(item.toJSONObject())
         }

        do {
            let data:Data! = try JSONSerialization.data(withJSONObject: playlistArray as Any, options:.prettyPrinted)

            parentView?.onPlaylist?(["playlist": String(data:data as Data, encoding:String.Encoding.utf8) as Any])
        } catch {
            JWLog.e("Error converting dictionary to JSON data: \(error)")
        }
    }

    override func jwplayerPlaylistHasCompleted(_ player:JWPlayer) {
        super.jwplayerPlaylistHasCompleted(player)
        parentView?.onPlaylistComplete?([:])
    }

    override func jwplayer(_ player:JWPlayer, usesMediaType type:JWMediaType) {
        super.jwplayer(player, usesMediaType:type)
    }

    override func jwplayer(_ player:JWPlayer, seekedFrom oldPosition:TimeInterval, to newPosition:TimeInterval) {
        super.jwplayer(player, seekedFrom:oldPosition, to:newPosition)
        parentView?.onSeek?(["position": oldPosition, "offset": newPosition])
    }

    override func jwplayerHasSeeked(_ player:JWPlayer) {
        super.jwplayerHasSeeked(player)
        parentView?.onSeeked?(["position": player.time.position])
    }

    override func jwplayer(_ player:JWPlayer, playbackRateChangedTo rate:Double, at time:TimeInterval) {
        super.jwplayer(player, playbackRateChangedTo:rate, at:time)
        parentView?.onRateChanged?(["rate": rate, "at": time])
    }

    override func jwplayer(_ player:JWPlayer, updatedCues cues:[JWCue]) {
        super.jwplayer(player, updatedCues:cues)
    }

    // MARK: - JWPlayer Ad Delegate

    override func jwplayer(_ player: JWPlayer, adEvent event: JWAdEvent) {
        super.jwplayer(player, adEvent:event)
        parentView?.onAdEvent?(["client": event.client.rawValue, "type": event.type.rawValue])
    }

    // MARK: - JWPlayer Cast Delegate
#if USE_GOOGLE_CAST
    override func castController(_ controller:JWCastController, castingBeganWithDevice device:JWCastingDevice) {
        super.castController(controller, castingBeganWithDevice:device)
        parentView?.onCasting?(["device": device.name, "active": true, "available": true])
    }

    override func castController(_ controller:JWCastController, castingEndedWithError error: Error?) {
        super.castController(controller, castingEndedWithError:error)
        parentView?.onCastingEnded?(["error": error as Any])
    }

    override func castController(_ controller:JWCastController, castingFailedWithError error: Error) {
        super.castController(controller, castingFailedWithError:error)
        parentView?.onCastingFailed?(["error": error as Any])
    }

    override func castController(_ controller:JWCastController, connectedTo device: JWCastingDevice) {
        super.castController(controller, connectedTo:device)
        let dict:NSMutableDictionary! = NSMutableDictionary()

        dict.setObject(device.name, forKey:"name" as NSCopying)
        dict.setObject(device.identifier, forKey:"identifier" as NSCopying)

        do {
            let data:Data! = try JSONSerialization.data(withJSONObject: dict as Any, options:.prettyPrinted)

            parentView?.onConnectedToCastingDevice?(["device": String(data:data as Data, encoding:String.Encoding.utf8) as Any])
        } catch {
            JWLog.e("Error converting dictionary to JSON data: \(error)")
        }
    }

    override func castController(_ controller:JWCastController, connectionFailedWithError error: Error) {
        super.castController(controller, connectionFailedWithError:error)
        parentView?.onConnectionFailed?(["error": error as Any])
    }

    override func castController(_ controller:JWCastController, connectionRecoveredWithDevice device:JWCastingDevice) {
        super.castController(controller, connectionRecoveredWithDevice:device)
        parentView?.onConnectionRecovered?([:])
    }

    override func castController(_ controller:JWCastController, connectionSuspendedWithDevice device:JWCastingDevice) {
        super.castController(controller, connectionSuspendedWithDevice:device)
        parentView?.onConnectionTemporarilySuspended?([:])
    }

    override func castController(_ controller: JWCastController, devicesAvailable devices:[JWCastingDevice]) {
        super.castController(controller, devicesAvailable:devices)
        parentView?.availableDevices = devices

        var devicesInfo: [[String: Any]] = []
        for device in devices {
            var dict: [String: Any] = [:]

            dict["name"] = device.name
            dict["identifier"] = device.identifier

            devicesInfo.append(dict)
        }

        do {
            let data:Data! = try JSONSerialization.data(withJSONObject: devicesInfo as Any, options:.prettyPrinted)

            parentView?.onCastingDevicesAvailable?(["devices": String(data:data as Data, encoding:String.Encoding.utf8) as Any])
        } catch {
            JWLog.e("Error converting dictionary to JSON data: \(error)")
        }
    }

    override func castController(_ controller: JWCastController, disconnectedWithError error: (Error)?) {
        super.castController(controller, disconnectedWithError:error)
        parentView?.onDisconnectedFromCastingDevice?(["error": error as Any])
    }
#endif

    // MARK: - JWPlayer AV Delegate

    override func jwplayer(_ player:JWPlayer, audioTracksUpdated levels:[JWMediaSelectionOption]) {
        super.jwplayer(player, audioTracksUpdated:levels)
        parentView?.onAudioTracks?([:])
    }

    override func jwplayer(_ player:JWPlayer, audioTrackChanged currentLevel:Int) {
        super.jwplayer(player, audioTrackChanged:currentLevel)
    }

    override func jwplayer(_ player:JWPlayer, captionPresented caption:[String], at time:JWTimeData) {
        super.jwplayer(player, captionPresented:caption, at:time)
    }

    override func jwplayer(_ player:JWPlayer, captionTrackChanged index:Int) {
        super.jwplayer(player, captionTrackChanged:index)
        parentView.onCaptionsChanged?(["index": index])
    }

    override func jwplayer(_ player:JWPlayer, qualityLevelChanged currentLevel:Int) {
        super.jwplayer(player, qualityLevelChanged:currentLevel)
    }

    override func jwplayer(_ player:JWPlayer, qualityLevelsUpdated levels:[JWVideoSource]) {
        super.jwplayer(player, qualityLevelsUpdated:levels)
    }

    override func jwplayer(_ player:JWPlayer, updatedCaptionList options:[JWMediaSelectionOption]) {
        super.jwplayer(player, updatedCaptionList:options)

        var tracks: [[String: Any]] = []
        for track in player.captionsTracks {
            var dict: [String: Any] = [:]
            dict["label"] = track.name
            dict["default"] = track.defaultOption  
            tracks.append(dict)
        }
        let currentIndex = player.currentCaptionsTrack
        parentView.onCaptionsList?(["index": currentIndex, "tracks": tracks])
    }

    override func viewWillTransition(to size: CGSize, with coordinator: UIViewControllerTransitionCoordinator) {
        super.viewWillTransition(to: size, with: coordinator)
        coordinator.animate(alongsideTransition: { _ in
            let orientation = UIDevice.current.orientation
            switch orientation {
            case .portrait, .portraitUpsideDown:
                if self.parentView?.currentConfig["exitFullScreenOnPortrait"] as? Bool ?? false {
                    super.dismissFullScreen(animated: true)
                }
            default:
                break
            }
        })
    }

}

/// JWPlayerKit's fullscreen controller with two fixes:
///
/// 1. Size. JWPlayerKit sets the fullscreen view's frame to
///    `UIScreen.main.bounds` (on appear and on every layout pass). On iPhone Duo
///    `UIScreen.main` is always the cover display, so on the open display the
///    player filled only a cover-sized corner and kept the folded size after
///    unfold. The root view swaps that frame for its container's bounds;
///    wherever the window fills the screen the two are equal.
///
/// 2. Orientation on iPhone Duo. On the open display iOS rejects programmatic
///    orientation requests, and the open display keeps the last orientation mask
///    requested on the cover display, so it can't rotate after a portrait or
///    landscape request. On Duo this controller therefore:
///    - gets landscape on the cover display only from its landscape-only
///      `supportedInterfaceOrientations` (UIKit rotates when it is presented),
///      without JWPlayerKit's geometry request (JS also sets
///      `landscapeOnFullScreen: false`);
///    - ends every dismissal with a request that allows every orientation.
class RNJWFullScreenViewController: JWFullScreenViewController {

    private static let isIPhoneDuo: Bool = {
        if let simulated = ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] {
            return simulated == "iPhone19,4"
        }
        var systemInfo = utsname()
        uname(&systemInfo)
        let model = withUnsafeBytes(of: &systemInfo.machine) { bytes in
            String(decoding: bytes.prefix(while: { $0 != 0 }), as: UTF8.self)
        }
        return model == "iPhone19,4"
    }()

    private weak var dismissingScene: UIWindowScene?

    override init(nibName nibNameOrNil: String?, bundle nibBundleOrNil: Bundle?) {
        super.init(nibName: nibNameOrNil, bundle: nibBundleOrNil)
        if Self.isIPhoneDuo {
            // JWPlayerViewController sets this only with forceLandscapeOnFullScreen,
            // which is off on Duo.
            displayInLandscape = true
        }
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
    }

    override func loadView() {
        let rootView = ContainerSizedView(frame: UIScreen.main.bounds)
        rootView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view = rootView
    }

    override func viewDidAppear(_ animated: Bool) {
        // JWFullScreenViewController.viewDidAppear requests landscape geometry
        // when displayInLandscape is set; skip that request on Duo.
        let skipRequest = Self.isIPhoneDuo && displayInLandscape
        if skipRequest { displayInLandscape = false }
        super.viewDidAppear(animated)
        if skipRequest { displayInLandscape = true }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        dismissingScene = view.window?.windowScene
    }

    /// While this controller is dismissed, RNScreens and JWPlayerViewController
    /// request portrait geometry to rotate the cover display back. On Duo, end
    /// with a request that allows every orientation, so the open display can
    /// rotate after unfold; the root controller's portrait-only mask keeps the
    /// cover display portrait. JWPlayerViewController sends its request
    /// asynchronously after this callback, so ours waits a moment to be last.
    /// On the open display iOS rejects it, which is fine: nothing changes there.
    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        guard Self.isIPhoneDuo, #available(iOS 16.0, *) else { return }
        let scene = dismissingScene
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
            scene?.requestGeometryUpdate(.iOS(interfaceOrientations: .allButUpsideDown)) { _ in }
        }
    }
}

/// Replaces a frame of exactly `UIScreen.main.bounds` (what JWPlayerKit
/// assigns) with the superview's bounds. Other frames, such as those of the
/// present/dismiss animation, pass through unchanged.
private final class ContainerSizedView: UIView {
    override var frame: CGRect {
        get { super.frame }
        set {
            if let container = superview?.bounds, !container.isEmpty,
               newValue == UIScreen.main.bounds, container != newValue {
                super.frame = container
            } else {
                super.frame = newValue
            }
        }
    }
}
