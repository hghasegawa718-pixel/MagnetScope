$(function() {

	var v = $("#ckey").val();
	//获取搜索接口地址
	var dhturl = $("#dhturl").val();
	var num = urlRequest("pageindex");
	if (num == null) {
		num = 1;
	}
	   
	//var v = urlRequest("wd");
	//var vpageindex = urlRequest("pageindex");
	//if (vpageindex == null) {
	//    vpageindex = 0;
	//}

	//$("#ckey").val();


	var senddata = null;
	if (v != null) {
		senddata = { key: v, type: "all", from: num };
		$.ajax({
			url: dhturl,
			type: 'post',
			dataType: 'json',
			async: true,
			cache: false,
			data: senddata,
			success: function(rdata) {
				//var jsonObj = JSON.parse(rdata.data.infos);

				var result = "";
				var html = "";
				//var total_pages = Math.ceil(jsonObj.sum / 20);
				var total_pages = rdata.data.infos.page;
				//var dataparam = {
				//    key: v,
				//    from: 0
				//};

				display_pages(total_pages, 1, v, "all", num, dhturl, rdata);
			},
			error: function(data) {
				//alert("error2");
			}
		});
	}

	$("#searchBtn").bind("click", function() {
		var vv = $("#upquery").val();
		var al = $("#infoid").val();
		if (al != "" || al == "undefined") {
			var enstr = encryptByDES_ModelCBC(vv, "12345678", "12345678");
			window.open("/list.html?ie=utf-8&key=" + enstr + "&pageindex=1", "_self");
		} else {
			getdata(vv, dhturl);
		}
	});
	$('#upquery').bind('keypress', function(event) {
		var vv = $("#upquery").val();
		var al = $("#infoid").val();
		if (event.keyCode == "13") {
			var al = $("#infoid").val();
			if (al != "" || al == "undefined") {
				var enstr = encryptByDES_ModelCBC(vv, "12345678", "12345678");
				window.open("/list.html?ie=utf-8&key=" + enstr + "&pageindex=1", "_self");
			} else {
				getdata(vv, dhturl);
			}
		}
	});

	$("#su").bind("click", function() {
		var vv = $("#key").val();
		var al = $("#infoid").val();
		if (al != "" || al == "undefined") {
			var enstr = encryptByDES_ModelCBC(vv, "12345678", "12345678");
			window.open("/list.html?ie=utf-8&key=" + enstr + "&pageindex=1", "_self");
		} else {
			getdata(vv, dhturl);
		}
	});
	$("#upquery").val(v);
})


var urlRequest = function(name) {
	var reg = new RegExp("(^|&)" + name + "=([^&]*)(&|$)");
	var r = window.location.search.substr(1).match(reg);
	if (r != null) { return decodeURIComponent(r[2]); } else { return null; }
};

//des
//DES 解密 加密
function encryptByDES_ModelCBC(message, key, iv) {
	var keyHex = CryptoJS.enc.Utf8.parse(key);
	var ivHex = CryptoJS.enc.Utf8.parse(iv);
	encrypted = CryptoJS.DES.encrypt(message, keyHex, {
		iv: ivHex,
		mode: CryptoJS.mode.CBC,
		padding: CryptoJS.pad.Pkcs7
	}
	);
	//默认返回
	var hexStr = encrypted.ciphertext.toString().toUpperCase();
	console.log('加密后的数据:' + hexStr);

	//转64
	var oldHexStr = CryptoJS.enc.Hex.parse(hexStr);
	console.log(oldHexStr);
	var base64Str = CryptoJS.enc.Base64.stringify(oldHexStr);
	console.log('转为Base64的字符串:' + base64Str);


	return base64Str;
}
//DES 解密

function decryptByDES(ciphertext, key) {
	var keyHex = CryptoJS.enc.Utf8.parse(key);
	// direct decrypt ciphertext
	var decrypted = CryptoJS.DES.decrypt({
		ciphertext: CryptoJS.enc.Base64.parse(ciphertext)
	}, keyHex, {
		mode: CryptoJS.mode.ECB,
		padding: CryptoJS.pad.Pkcs7
	});
	return decrypted.toString(CryptoJS.enc.Utf8);
}

function getdata(vv, type, dhturl) {

	$(".results").empty();
	$(".num-tips").text("为您找到相关结果0个");
	$("#pagination1").empty();
	senddata = { key: vv, type: type, from: 1 };

	$.ajax({
		url: dhturl,
		type: 'post',
		dataType: 'json',
		async: false,
		cache: false,
		data: senddata,
		success: function(rdata) {
			//var jsonObj = JSON.parse(jsonDate);
			var result = "";
			var html = "";
			//var total_pages = Math.ceil(jsonObj.sum / 20);
			var total_pages = rdata.data.infos.page;
			//var dataparam = {
			//    key: v,
			//    from: 0
			//};

			display_pages(total_pages, 1, vv, type, 1, dhturl, rdata);
			//$('#pagination1').jqPaginator('option', {
			//    currentPage: 1  //将当前页修改为第一页
			//});

		},
		error: function(data) {
			//alert("error1");
		}
	});
}


var display_pages = function(total_pages, current_page, key, type, num, dhturl, redata) {
	if(total_pages == 0){
		var tempHtml = "<div class=\"vrwrap\" style=\"width:548px\"><h3 class=\"vrTitle\"><a id=\"sogou_vr_30000909_1\" target=\"_blank\" cachestrategy=\"qcr:-1\" href=\"/list.html?ie=utf-8&key=o8ms12z4z9E=\">"+key+"</a>    </h3>   <div class=\"strBox\">        <div class=\"str_info_div\">            <p class=\"str_info\">                <span class=\"str-c-txt blue-color\" id=\"sogou_vr_30000909_pink_1\"> <strong>[</strong>                   <i>资源文件</i>           <strong>]</strong>       </span>       <em>           <!--red_beg-->           <!--red_end-->       </em><em>"+key+"</em> </p>   <div class=\"fb\">        <cite id=\"cacheresult_info_1\">2024-04-08</cite>               </div>           </div>       </div>       <script>           declare(\"vr.tpl503\", \"inline\");           define(\"\", [\"vr.tpl503\"],           function (func) {               func(503, \"30000909\", 1);               });</script>   </div>";
		$(".resultsx").html(tempHtml);
		return;
	}
	var if_firstime = true;
	$('#pagination1').jqPaginator({
		totalPages: total_pages,
		pageSize: 20,
		//totalCounts :20,
		// visiblePages: 10,
		//currentPage: Math.round(num),
		currentPage: current_page,
		first: '<li class="first"><a href="javascript:void(0);">First</a></li>',
		prev: '<li class="prev"><a href="javascript:void(0);">Previous</a></li>',
		next: '<li class="next"><a href="javascript:void(0);">Next</a></li>',
		last: '<li class="last"><a href="javascript:void(0);">Last</a></li>',
		page: '<li class="page"><a href="javascript:void(0);">{{page}}</a></li>',
		onPageChange: function(p) {
			if (if_firstime) {
				if_firstime = false;
			}
			else {
				//var enc = encodeURIComponent(key);
				var enstr = encryptByDES_ModelCBC(key, "12345678", "12345678");
				history.replaceState(0, 0, "list.html?ie=utf-8&key=" + enstr + "&type=" + type + "&from=" + p + "");
				$.ajax({
					url: dhturl,
					type: 'post',
					dataType: 'json',
					async: true,
					cache: false,
					data: {
						key: key,
						from: p,
						type: type
					},
					success: function(rdata) {
						//var jsonObj = JSON.parse(jsonDate);
						//jsonObj.data
						renderTable(rdata);

						$(document).attr("title", key);
					}
				});

				// $('#text').html('当前第' + num + '页');
				// alert("success");
				//var msg = data.msg[0].data;

				//dfun(jsonObj.sum);
			}
		}
	});
	renderTable(redata);
	if_firstime = false;
}

var renderTable = function(jdata) {

	$(".results").empty();
	var html = "";
	$(".num-tips").text("温馨提示：本平台不存储任何资源，仅提供DHT网络检索服务;搜索引擎为您找到相关结果约" + jdata.data.infos.sum + "个");

	$.each(jdata.data.infos.torrent, function(idx, obj) {
		//content_left
		var strname = obj.name_IK;
		var category = obj.category;
		var last_seen = obj.last_seen;
		var name_simple = obj.name_simple.substr(0, 20);
		strname = strname.replace(/b/g, "em");
		strname = strname.replace("</b>/g", "</em>");
		html += '<div class="vrwrap" style="width:548px">';
		html += '<h3 class="vrTitle">';
		html += '<a id="sogou_vr_30000909_1" target="_blank" cachestrategy="qcr:-1" href="/info/' + obj.id_IK + '.html" target="_blank">';
		html += name_simple;
		html += '        </a>';
		html += '    </h3>';
		html += '   <div class="strBox">';
		html += '        <div class="str_info_div">';
		html += '            <p class="str_info">';
		html += '                <span class="str-c-txt blue-color" id="sogou_vr_30000909_pink_1">';
		html += '                    <strong>[</strong>';
		html += '                   <i>' + category + '</i>';
		html += '           <strong>]</strong>';
		html += '       </span>';
		html += '       <em>';
		html += '           <!--red_beg-->';
		html += '           <!--red_end-->';
		html += '       </em>' + strname + '';
		html += '   </p>';
		html += '   <div class="fb"> ';

		html += '       <cite id="cacheresult_info_1">' + last_seen + '</cite>';
		html += '               </div>';
		html += '           </div>';
		html += '       </div>';

		html += '   </div>';


	});

	$(".resultsx").html(html);
}