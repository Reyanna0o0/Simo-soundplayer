import SwiftUI
import ResourceAccessCore

/// UI and database both derive paths relative to the chosen work. The locator
/// always remains the full source-relative path.
struct NASVersionSelection {
    let options: [CatalogGrouping.Option]
    let extras: Int

    static func root(_ paths:[ResourcePath], folder:NASIndexedWork?) -> String {
        if let folder { return folder.folder.string }
        guard let first = paths.first else { return "" }
        var shared = Array(first.components.dropLast())
        for path in paths.dropFirst() {
            while !path.components.dropLast().starts(with:shared) { shared.removeLast() }
        }
        if let i = shared.lastIndex(where: { FolderNameParser.literalCodes(in:$0).count == 1 }) {
            return shared.prefix(i+1).joined(separator:"/")
        }
        // Do not discard a bonus, format or effect directory in a manual selection.
        while let last = shared.last,
              CatalogGrouping.category(last+"/01.wav") != .main || CatalogGrouping.effect(last) != nil ||
              ["wav","mp3","flac","aac","m4a"].contains(last.lowercased()) { shared.removeLast() }
        return shared.joined(separator:"/")
    }

    init(_ paths:[ResourcePath], folder:NASIndexedWork?) {
        let root = Self.root(paths,folder:folder)
        let skip = root.isEmpty ? 0 : root.count + 1
        let names = paths.map { String($0.string.dropFirst(skip)) }
        options = CatalogGrouping.folderOptions(names)
        extras = paths.count - options.reduce(0) { $0 + $1.files.count }
    }
}

struct NASVersionSection: View {
    let plan: NASVersionSelection
    @Binding var selected: String?
    var body:some View {
        Section {
            ForEach(Array(plan.options.enumerated()),id:\.element.id) { index, option in
                HStack(spacing:12) {
                    Button {
                        selected=option.id
                    } label: {
                        HStack(spacing:12) {
                            Image(systemName:selected == option.id ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(selected == option.id ? AppTheme.primaryText : AppTheme.secondaryText)
                            VStack(alignment:.leading,spacing:4) {
                                Text(option.title).multilineTextAlignment(.leading).foregroundStyle(AppTheme.primaryText)
                                Text("\(option.files.count) 轨 · \(option.files.first ?? "")")
                                    .lineLimit(2).font(.caption).foregroundStyle(AppTheme.secondaryText)
                            }
                            Spacer(minLength:0)
                        }.contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityIdentifier("nasVersion-\(index)")
                        .accessibilityAddTraits(selected == option.id ? .isSelected : [])
                    NavigationLink {
                        AppList {
                            ForEach(option.files,id:\.self) { name in Text(name).textSelection(.enabled) }
                        }.navigationTitle(option.title).navigationBarTitleDisplayMode(.inline)
                            .appPageBackground().appNavigationColors()
                    } label: {
                        Image(systemName:"list.bullet").frame(width:28,height:40)
                    }.accessibilityLabel("查看版本曲目").buttonStyle(.borderless).fixedSize()
                }
            }
            Button { selected=nil } label: {
                Label("按原文件夹分组",systemImage:selected == nil ? "checkmark.circle.fill":"circle")
                    .foregroundStyle(AppTheme.primaryText)
            }.buttonStyle(.plain).accessibilityIdentifier("nasAllVersions")
        } header: { Text("本篇文件夹") } footer: {
            VStack(alignment:.leading,spacing:4) {
                Text("默认保留原文件夹名。也可以选一个文件夹作为本篇，其他音轨和附件会一起入库。")
                if plan.extras>0 { Text("另有 \(plan.extras) 条音轨直接放在作品根目录，按原分类显示。") }
            }
        }
    }
}

struct NASVersionSheet:View {
    let folder:NASIndexedWork
    let plan:NASVersionSelection
    let confirm:(String?)->Void
    @Environment(\.dismiss) private var dismiss
    @State private var selected:String?

    init(folder:NASIndexedWork, confirm:@escaping (String?)->Void) {
        self.folder=folder; self.confirm=confirm
        let choices=NASVersionSelection(folder.paths,folder:folder)
        plan=choices
    }

    var body:some View {
        NavigationStack {
            AppForm {
                Section {
                    Text(folder.title).font(.headline).lineLimit(3)
                    Text("\(folder.paths.count) 条音轨 · \(folder.otherFiles?.count ?? 0) 个其他文件")
                        .font(.subheadline).foregroundStyle(AppTheme.secondaryText)
                    if folder.unsupportedCount>0 {
                        Text("其中 \(folder.unsupportedCount) 个音频文件暂不能直接播放，可在「作品文件」中查看。")
                            .font(.footnote)
                    }
                }
                NASVersionSection(plan:plan,selected:$selected)
            }
            .navigationTitle("作品分组").navigationBarTitleDisplayMode(.inline)
            .appPageBackground().appNavigationColors()
            .toolbar {
                ToolbarItem(placement:.cancellationAction) { Button("取消"){dismiss()} }
                ToolbarItem(placement:.confirmationAction) {
                    Button("全部入库"){confirm(selected)}.accessibilityIdentifier("nasConfirmVersion")
                }
            }
        }
    }
}
