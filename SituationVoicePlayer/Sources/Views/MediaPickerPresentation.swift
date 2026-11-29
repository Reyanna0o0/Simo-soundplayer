import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

private struct MediaPickerActionKey: EnvironmentKey {
    static let defaultValue: (MediaPickerRequest) -> Void = { _ in }
}

extension EnvironmentValues {
    var presentMediaPicker: (MediaPickerRequest) -> Void {
        get { self[MediaPickerActionKey.self] }
        set { self[MediaPickerActionKey.self] = newValue }
    }
}

/// Attach once to the editor's NavigationStack, outside its lazy Form rows.
/// Freeze the source, target and callback for one presentation. Playback updates
/// must not reconfigure the system browser or replace its scrolling controller.
private struct MediaPickerPresentation: ViewModifier {
    @ObservedObject var presenter: MediaPickerPresenter

    private var photoRequest: Binding<MediaPickerRequest?> {
        Binding(get: {
            guard case .photos = presenter.request?.source else { return nil }
            return presenter.request
        }, set: { next in
            // A photo sheet's late dismissal must not clear a newer file import.
            guard case .photos = presenter.request?.source else { return }
            presenter.request = next
        })
    }

    func body(content: Content) -> some View {
        let currentFileRequest = presenter.request
        content
            .environment(\.presentMediaPicker, presenter.present)
            .sheet(item: photoRequest, onDismiss: presenter.didDismiss) { current in
                SystemPhotoPicker { selection in
                    presenter.finish(current, selection: selection)
                }
                .ignoresSafeArea()
                .interactiveDismissDisabled(false)
            }
            .fileImporter(isPresented: $presenter.isFilePickerPresented,
                          allowedContentTypes: presenter.fileContentTypes,
                          allowsMultipleSelection: false) { result in
                guard let currentFileRequest else { return }
                presenter.finishFileImport(currentFileRequest, result: result)
            } onCancellation: {
                guard let currentFileRequest else { return }
                presenter.cancelFileImport(currentFileRequest)
            }
            .alert("无法读取文件", isPresented: Binding(
                get: { presenter.fileImportError != nil },
                set: { if !$0 { presenter.fileImportError = nil } }
            )) {
                Button("确定") { presenter.fileImportError = nil }
            } message: {
                Text(presenter.fileImportError ?? "")
            }
    }
}

extension View {
    func mediaPickerPresentation(_ presenter: MediaPickerPresenter) -> some View {
        modifier(MediaPickerPresentation(presenter: presenter))
    }
}

// Keep the stable Photos controller; Files owns its presentation through the
// native fileImporter above so its automatic dismissal cannot lose a result.
struct SystemPhotoPicker: UIViewControllerRepresentable {
    let onFinish: (MediaPickerRequest.Selection?) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    func makeUIViewController(context: Context) -> PHPickerViewController {
        var configuration = PHPickerConfiguration()
        configuration.filter = .images
        configuration.selectionLimit = 1
        let picker = PHPickerViewController(configuration: configuration)
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: PHPickerViewController, context: Context) {
        // Preserve selection and scrolling when playback/statistics refresh.
    }

    static func dismantleUIViewController(_ controller: PHPickerViewController, coordinator: Coordinator) {
        controller.delegate = nil
        coordinator.invalidate()
    }

    final class Coordinator: NSObject, PHPickerViewControllerDelegate {
        private var onFinish: ((MediaPickerRequest.Selection?) -> Void)?

        init(onFinish: @escaping (MediaPickerRequest.Selection?) -> Void) { self.onFinish = onFinish }

        func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
            let callback = onFinish
            onFinish = nil
            callback?(results.first.map { .photo(LibraryPhotoSelection(provider: $0.itemProvider)) })
        }

        func invalidate() { onFinish = nil }
    }
}
